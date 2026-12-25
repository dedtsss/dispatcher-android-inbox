package ru.bruce.dispatcherinbox.ui.capture

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import ru.bruce.dispatcherinbox.capture.CaptureOutbox
import ru.bruce.dispatcherinbox.capture.CaptureSaveWorker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.bruce.dispatcherinbox.data.AttachmentDraft
import ru.bruce.dispatcherinbox.data.InboxRepository
import ru.bruce.dispatcherinbox.data.InboxSource
import ru.bruce.dispatcherinbox.data.InboxStatus
import ru.bruce.dispatcherinbox.data.InboxItemWithAttachments
import ru.bruce.dispatcherinbox.data.SettingsRepository
import ru.bruce.dispatcherinbox.util.AudioFeedbackManager
import ru.bruce.dispatcherinbox.util.VoiceRecorder

data class CaptureUiState(
    val text: String = "",
    val attachments: List<AttachmentDraft> = emptyList(),
    val isRecording: Boolean = false,
    val recordingSeconds: Long = 0,
    val driveConnected: Boolean = false,
    val assistantOpenMode: String? = null,
    val autoStartAssistantRecording: Boolean = false,
    val measuredAtMs: Long = 0,
    val recordingAmplitude: Float = 0f,
    val recordingLevels: List<Float> = RecordingLevelMeter.emptyHistory(),
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val isError: Boolean = false,
    val localCommitted: Boolean = false,
    val handedOff: Boolean = false,
    val failedSaves: List<String> = emptyList(),
    val savedOriginalBytes: Long = 0,
    val defaultOpenMode: String? = null,
    val recentItems: List<InboxItemWithAttachments> = emptyList(),
)

/** Переход публикуется до остановки рекордера: в каждом кадре после отмены уровень уже нулевой. */
internal fun CaptureUiState.cancelingRecording() = copy(
    isRecording = false, isBusy = true, measuredAtMs = 0, recordingSeconds = 0,
    recordingAmplitude = 0f, recordingLevels = RecordingLevelMeter.emptyHistory(),
    statusMessage = "Отменяем текущую запись…", isError = false,
)

internal class CaptureSession(
    private val application: Application,
    private val repository: InboxRepository,
    private val settingsRepository: SettingsRepository,
    private val source: String,
    amplitudeSource: (() -> Int)? = null,
) {
    val canRecordAgainAfterCommit: Boolean get() = source == InboxSource.MANUAL
    private val sessionScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate)
    private val recorder = VoiceRecorder(application)
    val lastRecorderDurationMs get() = recorder.lastRecordingDurationMs
    // Подмена доступна только конструктору теста; штатная Factory всегда читает MediaRecorder.
    private val readAmplitude = amplitudeSource ?: recorder::currentAmplitude
    private val levelMeter = RecordingLevelMeter()
    private val audioFeedback = AudioFeedbackManager()
    private val localState = MutableStateFlow(CaptureUiState())
    private val committedId = MutableStateFlow<String?>(null)
    private var amplitudeJob: kotlinx.coroutines.Job? = null
    private var captureId = java.util.UUID.randomUUID().toString()
    private var fileSelection: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    private var attachmentImportFailed = false
    private var stopping = false
    private var attachmentImportJob: kotlinx.coroutines.Job? = null
    private var rawVoicePath: String? = null
    private val journal = CaptureOutbox.draft(application, source)
    private var lastSavedId: String? = null
    val isCommitted get() = committedId.value != null && source == InboxSource.ASSISTANT

    private var writingScreen: String? = null

    init { restoreDraft() }

    private fun persistDraft(handoffRequested: Boolean = false, recordedVoiceId: String? = null): Boolean = runCatching {
        val json = org.json.JSONObject().put("captureId", captureId).put("text", localState.value.text)
            .put("rawVoicePath", rawVoicePath).put("handoffRequested", handoffRequested)
        recordedVoiceId?.let { json.put("recordedVoiceId", it) }
        writingScreen?.let { json.put("writingScreen", it) }
        json.put("attachments", org.json.JSONArray().apply { localState.value.attachments.forEach { d ->
            put(org.json.JSONObject().put("id", d.id).put("path", d.localPath).put("name", d.originalName)
                .put("mime", d.mimeType).put("size", d.sizeBytes).put("checksum", d.checksum))
        } })
        val stream = journal.startWrite()
        try { stream.write(json.toString().toByteArray(Charsets.UTF_8)); stream.fd.sync(); journal.finishWrite(stream) }
        catch (error: Exception) { journal.failWrite(stream); throw error }
        check(CaptureOutbox.read(journal).toString() == json.toString()) { "Запись журнала не подтверждена" }
    }.onFailure {
        localState.value = localState.value.copy(isError = true, statusMessage = "Не удалось записать журнал черновика: ${it.message}")
    }.isSuccess
    private fun restoreDraft() {
        if (!journal.baseFile.exists()) return
        runCatching {
            val json = journal.openRead().use { org.json.JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
            captureId = json.optString("captureId").ifBlank { captureId }
            val a = json.getJSONArray("attachments")
            val drafts = (0 until a.length()).map { i -> a.getJSONObject(i).let { d ->
                AttachmentDraft(d.getString("id"), d.getString("path"), d.optString("mime").takeIf { it.isNotBlank() },
                    d.optString("name").takeIf { it.isNotBlank() }, d.getLong("size"), d.optString("checksum").takeIf { it.isNotBlank() })
            } }.toMutableList()
            json.optString("writingScreen").takeIf { it.isNotBlank() && drafts.none { d -> d.id == it } }?.let {
                // Смерть процесса между записью PNG и фиксацией вложения: никогда не отправляем осиротевший файл.
                repository.discardUnattachedScreen(it)
            }
            val path = json.optString("rawVoicePath").takeIf { it.isNotBlank() && it != "null" }
            if (path != null && drafts.none { it.localPath == path }) {
                val file = java.io.File(path)
                if (file.exists()) drafts += AttachmentDraft(localPath = path, mimeType = "audio/mp4", originalName = file.name, sizeBytes = file.length(), checksum = null)
            }
            // Пустой журнал старой версии оставался после удаления последнего файла.
            // Это не восстановленный черновик. Не трогаем незавершённую передачу или аудио.
            if (drafts.isEmpty() && path == null && json.optString("text").isEmpty() &&
                !json.optBoolean("handoffRequested") && json.optString("writingScreen").isBlank()) {
                journal.delete()
                return
            }
            val failedHandoff = java.io.File(application.filesDir, "capture-save-failed-$captureId").exists()
            val pendingHandoff = json.optBoolean("handoffRequested", false) && !failedHandoff
            localState.value = localState.value.copy(text = json.optString("text"), attachments = drafts,
                handedOff = false,
                statusMessage = when {
                    failedHandoff -> "Не удалось сохранить запись. Черновик доступен — нажмите «Сохранить» для повтора"
                    pendingHandoff -> "Восстановлен черновик. Передача в очередь не подтверждена"
                    else -> "Восстановлен локальный черновик. Проверьте состав и аудио перед сохранением"
                }, isError = failedHandoff || path != null)
        }.onFailure { localState.value = localState.value.copy(statusMessage = "Не удалось прочитать черновик. Исходные файлы сохранены", isError = true) }
    }

    // StateFlow повторит commit новой Activity после конфигурационной смены/возврата в STARTED.
    val close = combine(committedId, localState) { committed, local ->
        (committed != null || local.handedOff) && source == InboxSource.ASSISTANT
    }.filter { it }.map { Unit }

    val state: StateFlow<CaptureUiState> = combine(
        localState,
        settingsRepository.settings,
        repository.items,
        CaptureOutbox.changes.map { CaptureOutbox.failed(application, source) }.flowOn(Dispatchers.IO),
    ) { local, settings, items, failed ->
        val saved = lastSavedId?.let { id -> items.firstOrNull { it.item.id == id } }
        val waitingForDrive = settings.driveAccount.isBlank() && saved != null && saved.item.status != InboxStatus.SYNCED
        val syncMessage = if (waitingForDrive) "На телефоне · Ждёт Drive" else when (saved?.item?.status) {
            InboxStatus.SYNCING -> "Отправляется"
            InboxStatus.SYNCED -> "Отправлено"
            InboxStatus.ERROR -> saved.item.lastError ?: "Ошибка отправки"
            InboxStatus.QUEUED -> "В очереди"
            else -> local.statusMessage
        }
        local.copy(
            failedSaves = failed,
            statusMessage = when {
                local.handedOff -> "Принято · сохраним и отправим"
                local.localCommitted -> "Сохранено на телефоне"
                else -> syncMessage
            },
            isError = !(local.localCommitted || (local.handedOff && saved != null)) && ((!waitingForDrive && saved?.item?.status == InboxStatus.ERROR) || local.isError),
            localCommitted = local.localCommitted || saved != null,
            savedOriginalBytes = if (saved != null)
                saved.attachments.sumOf { it.sizeBytes } + (saved.item.text?.toByteArray(Charsets.UTF_8)?.size ?: 0)
                else local.savedOriginalBytes,
            driveConnected = settings.driveAccount.isNotBlank(),
            assistantOpenMode = settings.assistantOpenMode,
            autoStartAssistantRecording = settings.autoStartAssistantRecording,
            defaultOpenMode = settings.defaultOpenMode,
            recentItems = items.take(4),
        )
    }.stateIn(
        sessionScope,
        SharingStarted.WhileSubscribed(5_000),
        CaptureUiState(),
    )

    fun setText(value: String) {
        if (stopping || isCommitted) return
        if (value != localState.value.text) { lastSavedId = null; captureId = java.util.UUID.randomUUID().toString() }
        localState.value = localState.value.copy(text = value, statusMessage = null, isError = false, localCommitted = false)
        persistDraft()
    }

    fun addAttachment(uri: Uri) {
        addAttachments(listOf(uri))
    }

    private var screenToken: String? = null
    fun beginScreenshot(): String? {
        if (stopping || isCommitted || localState.value.isBusy || fileSelection?.isCompleted == false) return null
        fileSelection = kotlinx.coroutines.CompletableDeferred()
        localState.value = localState.value.copy(isBusy = true, statusMessage = "Запрашиваем один снимок экрана", isError = false)
        return java.util.UUID.randomUUID().toString().also { screenToken = it }
    }

    fun wantsScreenshot(token: String) = screenToken == token
    fun finishScreenshot(token: String, image: android.graphics.Bitmap?, reason: String?) {
        if (token != screenToken) { image?.recycle(); return }
        if (image == null) {
            screenToken = null
            if (stopping) attachmentImportFailed = true
            localState.value = localState.value.copy(isBusy = stopping, isError = true, statusMessage = reason ?: "Снимок недоступен. Можно добавить файл вручную.")
            fileSelection?.complete(Unit)
            return
        }
        attachmentImportJob = sessionScope.launch {
            try {
                writingScreen = token
                check(persistDraft())
                val draft = repository.stageScreenshot(token, image)
                android.util.Log.i("CatchingProjection", "stage_write_complete")
                if (screenToken != token) {
                    android.util.Log.i("CatchingProjection", "stage_dropped_context_changed")
                    repository.discardDraft(draft)
                    return@launch
                }
                writingScreen = null
                val prev = localState.value.attachments
                captureId = java.util.UUID.randomUUID().toString()
                localState.value = localState.value.copy(attachments = prev + draft)
                if (!persistDraft()) {
                    localState.value = localState.value.copy(attachments = prev)
                    repository.discardDraft(draft)
                    error("Не удалось закрепить снимок в черновике")
                }
                lastSavedId = null
                android.util.Log.i("CatchingProjection", "stage_durable_draft")
                localState.value = localState.value.copy(isError = false, localCommitted = false, statusMessage = "Снимок добавлен в черновик")
            } catch (e: Exception) {
                if (screenToken == token) {
                    if (stopping) attachmentImportFailed = true
                    android.util.Log.i("CatchingProjection", "stage_failure type=${e.javaClass.simpleName}")
                    localState.value = localState.value.copy(statusMessage = "Снимок не добавлен. Можно выбрать файл.", isError = true)
                }
            } finally {
                if (writingScreen == token) writingScreen = null
                image.recycle()
                if (screenToken == token) {
                    screenToken = null; localState.value = localState.value.copy(isBusy = stopping); fileSelection?.complete(Unit)
                }
            }
        }
    }

    fun beginFileSelection() { if (!stopping && !isCommitted) fileSelection = kotlinx.coroutines.CompletableDeferred() }

    fun addAttachments(uris: List<Uri>) {
        if (isCommitted || (stopping && fileSelection?.isCompleted != false)) return
        val selectedUris = uris.distinct()
        if (selectedUris.isEmpty()) { fileSelection?.complete(Unit); return }
        lastSavedId = null
        localState.value = localState.value.copy(isBusy = true, localCommitted = false)
        attachmentImportJob = sessionScope.launch {
            localState.value = localState.value.copy(
                isBusy = true,
                statusMessage = if (selectedUris.size == 1) "Копируем файл…"
                else "Копируем файлов: ${selectedUris.size}…",
                isError = false,
            )
            val added = mutableListOf<AttachmentDraft>()
            var failedCount = 0
            selectedUris.forEach { uri ->
                runCatching { repository.stage(uri) }
                    .onSuccess(added::add)
                    .onFailure { failedCount += 1 }
            }
            localState.value = localState.value.copy(
                attachments = localState.value.attachments + added,
                isBusy = stopping,
                statusMessage = when {
                    failedCount == 0 && added.size == 1 -> "Файл добавлен"
                    failedCount == 0 -> "Добавлено файлов: ${added.size}"
                    added.isNotEmpty() -> "Добавлено: ${added.size}, ошибок: $failedCount"
                    else -> "Не удалось добавить выбранные файлы"
                },
                isError = failedCount > 0,
            )
            if (added.isNotEmpty()) captureId = java.util.UUID.randomUUID().toString()
            attachmentImportFailed = failedCount > 0
            persistDraft()

        }
        fileSelection?.complete(Unit)
    }

    fun removeAttachment(draft: AttachmentDraft) {
        if (stopping || isCommitted || localState.value.isBusy) return
        captureId = java.util.UUID.randomUUID().toString()
        localState.value = localState.value.copy(isBusy = true)
        attachmentImportJob = sessionScope.launch {
            val previous = localState.value.attachments
            localState.value = localState.value.copy(attachments = previous - draft, statusMessage = null)
            if (persistDraft()) {
                runCatching { repository.discardDraft(draft) }
                localState.value = localState.value.copy(isBusy = stopping)
            } else {
                localState.value = localState.value.copy(attachments = previous, isBusy = stopping)
            }
        }
    }

    fun startRecording() {
        if (stopping || localState.value.isRecording || localState.value.isBusy || isCommitted) return
        lastSavedId = null
        captureId = java.util.UUID.randomUUID().toString()
        runCatching {
            ru.bruce.dispatcherinbox.capture.RecordingService.begin(application, this, source, ::stopRecordingAndSave, ::cancelRecording)
            val voiceFile = repository.newVoiceFile()
            rawVoicePath = voiceFile.absolutePath
            check(persistDraft()) { "Не удалось защитить черновик. Освободите место и повторите" }
            recorder.start(voiceFile)
            audioFeedback.playStartSound()
            levelMeter.reset()
            localState.value = localState.value.copy(
                localCommitted = false,
                handedOff = false,
                isRecording = true,
                recordingAmplitude = 0f,
                recordingLevels = RecordingLevelMeter.emptyHistory(),
                recordingSeconds = 0,
                statusMessage = "Идёт запись",
                isError = false,
            )

            val started = android.os.SystemClock.elapsedRealtime()
            amplitudeJob?.cancel()
            amplitudeJob = sessionScope.launch {
                while (localState.value.isRecording) {
                    val measured = levelMeter.sample(readAmplitude())
                    localState.value = localState.value.copy(
                        recordingAmplitude = measured.level,
                        measuredAtMs = android.os.SystemClock.uptimeMillis(),
                        recordingLevels = measured.history,
                        recordingSeconds = (android.os.SystemClock.elapsedRealtime() - started) / 1000,
                    )
                    kotlinx.coroutines.delay(RecordingLevelMeter.SAMPLE_INTERVAL_MS)
                }
            }
        }.onFailure {
            ru.bruce.dispatcherinbox.capture.RecordingService.end(application, this)
            audioFeedback.playErrorSound()
            showError(it.message ?: "Не удалось начать запись")
        }
    }

    fun stopRecordingAndSave() {
        if (!localState.value.isRecording) return
        stopping = true
        amplitudeJob?.cancel()
        levelMeter.reset()
        localState.value = localState.value.copy(
            isRecording = false,
            recordingAmplitude = 0f,
            recordingLevels = RecordingLevelMeter.emptyHistory(),
            isBusy = true,
            statusMessage = "Сохраняем на телефоне…",
            isError = false,
        )
        sessionScope.launch {
            try {
                val file = withContext(Dispatchers.IO) { recorder.stop() }
                repository.makeVoiceDurable(file)
                ru.bruce.dispatcherinbox.capture.RecordingService.saving(application, this@CaptureSession, fileSelection?.isCompleted == false)
                audioFeedback.playStopSound()
                val voice = AttachmentDraft(
                    localPath = file.absolutePath,
                    mimeType = "audio/mp4",
                    originalName = file.name,
                    sizeBytes = file.length(),
                    checksum = null,
                )
                rawVoicePath = null
                localState.value = localState.value.copy(attachments = localState.value.attachments + voice)
                check(persistDraft()) { "Не удалось сохранить аудио в черновике. Черновик оставлен открытым" }
                if (fileSelection?.isCompleted == false) localState.value = localState.value.copy(statusMessage = "Микрофон остановлен. Завершите выбор файла для заметки")
                fileSelection?.await()
                attachmentImportJob?.join()
                check(!attachmentImportFailed) { "Аудио сохранено в черновике. Не все выбранные файлы добавлены: повторите выбор файла или сохраните доступный состав" }
                check(persistDraft(handoffRequested = true, recordedVoiceId = voice.id)) {
                    "Не удалось закрепить передачу записи. Черновик оставлен открытым"
                }
                val id = captureId
                withContext(Dispatchers.IO) {
                    CaptureOutbox.seal(application, source, id)
                    CaptureSaveWorker.enqueue(application, source, id)
                }
                lastSavedId = id
                if (source == InboxSource.ASSISTANT) committedId.value = id
                releaseEditor()
                localState.value = CaptureUiState(handedOff = source == InboxSource.ASSISTANT,
                    statusMessage = "Принято · сохраним и отправим")
            } catch (error: Exception) {
                // Если снимок уже изъят из редактора, повтор использует тот же номер и те же оригиналы.
                if (CaptureOutbox.pending(application, source, captureId).baseFile.isFile) {
                    val id = captureId
                    CaptureOutbox.noteFailure(id)
                    releaseEditor()
                    localState.value = CaptureUiState()
                    withContext(Dispatchers.IO) { CaptureOutbox.fail(application, id, error) }
                } else persistDraft(handoffRequested = false)
                rawVoicePath?.let { path ->
                    val file = java.io.File(path)
                    if (file.exists() && localState.value.attachments.none { it.localPath == path }) {
                        localState.value = localState.value.copy(attachments = localState.value.attachments + AttachmentDraft(
                            localPath = path, mimeType = "audio/mp4", originalName = "Незавершённая-${file.name}", sizeBytes = file.length(), checksum = null))
                        persistDraft()
                    }
                }
                showError(error.message ?: "Не удалось сохранить запись")
                audioFeedback.playErrorSound()
            } finally {
                stopping = false
                ru.bruce.dispatcherinbox.capture.RecordingService.end(application, this@CaptureSession)
            }
        }
    }

    fun cancelRecording() {
        if (!localState.value.isRecording) return
        screenToken?.let { screenToken = null; fileSelection?.complete(Unit) }
        amplitudeJob?.cancel()
        levelMeter.reset()
        stopping = true
        localState.value = localState.value.cancelingRecording()
        sessionScope.launch {
            try {
                withContext(Dispatchers.IO) { recorder.cancel() }
                rawVoicePath = null
                captureId = java.util.UUID.randomUUID().toString()
                if (localState.value.text.isEmpty() && localState.value.attachments.isEmpty()) {
                    journal.delete()
                    check(!journal.baseFile.exists()) { "Не удалось очистить журнал отменённой диктовки" }
                } else check(persistDraft()) { "Текстовый черновик не удалось обновить. Повторите отмену" }
                ru.bruce.dispatcherinbox.capture.RecordingService.end(application, this@CaptureSession)
                localState.value = localState.value.copy(isBusy = false, statusMessage = "Запись отменена. Текст и вложения сохранены", isError = false)
            } catch (error: Exception) {
                ru.bruce.dispatcherinbox.capture.RecordingService.end(application, this@CaptureSession)
                showError(error.message ?: "Не удалось отменить запись; черновик оставлен доступным")
            } finally { stopping = false }
        }
    }

    private fun releaseEditor() {
        captureId = java.util.UUID.randomUUID().toString()
        rawVoicePath = null
        fileSelection = null
        attachmentImportJob = null
        attachmentImportFailed = false
    }

    fun retryFailedSave(id: String) {
        if (id !in CaptureOutbox.failed(application, source)) return
        CaptureOutbox.clearFailure(application, id)
        sessionScope.launch {
            try { CaptureSaveWorker.enqueue(application, source, id, retry = true) }
            catch (e: Exception) { CaptureOutbox.fail(application, id, e) }
        }
    }

    fun onAudioPermissionDenied() {
        audioFeedback.playErrorSound()
        showError("Без доступа к микрофону запись голоса невозможна")
    }

    fun save() {
        if (localState.value.isBusy || localState.value.isRecording || committedId.value != null && source == InboxSource.ASSISTANT) return
        val drafts = localState.value.attachments
        // Синхронно закрываем окно повторного нажатия до запуска coroutine.
        localState.value = localState.value.copy(isBusy = true)
        sessionScope.launch { saveInternal(drafts) }
    }

    private suspend fun saveInternal(drafts: List<AttachmentDraft>) {
        val text = localState.value.text
        if (text.isBlank() && drafts.isEmpty()) {
            showError("Введите текст или добавьте файл")
            return
        }
        localState.value = localState.value.copy(attachments = drafts, isBusy = true, statusMessage = "Сохраняем…")
        try {
            // Завершение Activity после commit не должно отменить очистку/постановку WorkManager.
            withContext(NonCancellable) {
                repository.save(text, drafts, source, onLocalCommit = { item ->
                    lastSavedId = item.id
                    localState.value = CaptureUiState(
                        statusMessage = "Сохранено на телефоне",
                        localCommitted = true,
                        savedOriginalBytes = drafts.sumOf { it.sizeBytes } + (item.text?.toByteArray(Charsets.UTF_8)?.size ?: 0),
                        defaultOpenMode = localState.value.defaultOpenMode,
                    )
                    attachmentImportFailed = false
                    attachmentImportJob = null
                    fileSelection = null
                    journal.delete()
                    java.io.File(application.filesDir, "capture-save-failed-$captureId").delete()
                    rawVoicePath = null
                    committedId.value = item.id
                    ru.bruce.dispatcherinbox.capture.RecordingService.end(application, this@CaptureSession)
                    captureId = java.util.UUID.randomUUID().toString()
                }, captureId = captureId)
            }
        } catch (error: Exception) {
            ru.bruce.dispatcherinbox.capture.RecordingService.end(application, this@CaptureSession)
            showError(error.message ?: "Не удалось сохранить запись")
        }
    }

    private fun showError(message: String) {
        amplitudeJob?.cancel()
        levelMeter.reset()
        localState.value = localState.value.copy(
            isBusy = false,
            isRecording = false,
            recordingAmplitude = 0f,
            recordingLevels = RecordingLevelMeter.emptyHistory(),
            statusMessage = message,
            isError = true,
        )
    }

}

class CaptureViewModel(
    application: Application,
    repository: InboxRepository,
    settingsRepository: SettingsRepository,
    source: String,
    amplitudeSource: (() -> Int)? = null,
) : AndroidViewModel(application) {
    // Сервис удерживает сессию записи независимо от уничтожения Activity/ViewModel.
    private val session = if (amplitudeSource != null) CaptureSession(application, repository, settingsRepository, source, amplitudeSource)
        else synchronized(sessions) {
            sessions[source]?.takeUnless { it.isCommitted } ?: CaptureSession(application, repository, settingsRepository, source).also { sessions[source] = it }
        }
    internal val isFinishedAssistantCapture get() = session.isCommitted
    val state get() = session.state
    val canRecordAgainAfterCommit get() = session.canRecordAgainAfterCommit
    internal val lastRecorderDurationMs get() = session.lastRecorderDurationMs
    val close get() = session.close
    fun setText(value: String) = session.setText(value)
    fun beginScreenshot() = session.beginScreenshot()
    fun wantsScreenshot(token: String) = session.wantsScreenshot(token)
    fun finishScreenshot(token: String, image: android.graphics.Bitmap?, reason: String?) = session.finishScreenshot(token, image, reason)
    fun beginFileSelection() = session.beginFileSelection()
    fun addAttachment(uri: Uri) = session.addAttachment(uri)
    fun addAttachments(uris: List<Uri>) = session.addAttachments(uris)
    fun removeAttachment(draft: AttachmentDraft) = session.removeAttachment(draft)
    fun startRecording() = session.startRecording()
    fun stopRecordingAndSave() = session.stopRecordingAndSave()
    fun cancelRecording() = session.cancelRecording()
    fun retryFailedSave(id: String) = session.retryFailedSave(id)
    fun onAudioPermissionDenied() = session.onAudioPermissionDenied()
    fun save() = session.save()
    companion object { private val sessions = mutableMapOf<String, CaptureSession>() }
    class Factory(
        private val application: Application,
        private val repository: InboxRepository,
        private val settingsRepository: SettingsRepository,
        private val source: String = InboxSource.MANUAL,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            CaptureViewModel(application, repository, settingsRepository, source) as T
    }
}
