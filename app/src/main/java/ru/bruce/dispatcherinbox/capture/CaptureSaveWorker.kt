package ru.bruce.dispatcherinbox.capture

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import ru.bruce.dispatcherinbox.DispatcherApplication
import ru.bruce.dispatcherinbox.data.AttachmentDraft
import ru.bruce.dispatcherinbox.data.DurableFiles

/** Переносит принятый оригинал в локальную базу и существующую очередь отправки. */
class CaptureSaveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val source = inputData.getString(KEY_SOURCE) ?: return Result.failure()
        val captureId = inputData.getString(KEY_CAPTURE_ID) ?: return Result.failure()
        if (source !in setOf(ru.bruce.dispatcherinbox.data.InboxSource.ASSISTANT, ru.bruce.dispatcherinbox.data.InboxSource.MANUAL)) return Result.failure()
        val journal = CaptureOutbox.pending(applicationContext, source, captureId)
        return try {
            val container = (applicationContext as DispatcherApplication).container
            // После commit процесс мог погибнуть до удаления задания или до постановки отправки.
            if (container.dao.getById(captureId) != null) {
                CaptureSaveProbe.beforeScheduling(captureId)
                container.syncScheduler.scheduleAfterCapture()
                journal.delete()
                CaptureOutbox.clearFailure(applicationContext, captureId)
                return Result.success()
            }
            val json = CaptureOutbox.read(journal)
            check(json.getString("captureId") == captureId && json.getBoolean("handoffRequested"))
            CaptureSaveProbe.beforeCopy(captureId)
            val attachments = json.getJSONArray("attachments").let { array -> (0 until array.length()).map { i ->
                array.getJSONObject(i).let { d -> AttachmentDraft(
                    id = d.getString("id"), localPath = d.getString("path"),
                    mimeType = d.optString("mime").takeIf { it.isNotBlank() },
                    originalName = d.optString("name").takeIf { it.isNotBlank() },
                    sizeBytes = d.getLong("size"), checksum = d.optString("checksum").takeIf(String::isNotBlank),
                ) }
            } }
            val rawVoice = json.optString("rawVoicePath").takeIf { it.isNotBlank() && it != "null" }
            val drafts = attachments.toMutableList()
            rawVoice?.let { path ->
                val file = java.io.File(path)
                check(file.isFile && file.length() > 0) { "Исходная диктовка недоступна" }
                if (drafts.none { it.localPath == path }) drafts += AttachmentDraft(
                    localPath = path, mimeType = "audio/mp4", originalName = file.name,
                    sizeBytes = file.length(), checksum = null,
                )
            }
            var text = json.optString("text")
            val voice = drafts.firstOrNull { it.mimeType?.startsWith("audio/") == true }
            if (text.isBlank() && voice != null) {
                try {
                    val settings = container.settingsRepository.settings.first()
                    val (provider, key) = container.settingsRepository.transcriptionCredentials(settings.transcriptionProvider)
                    if (key.isNotBlank()) kotlinx.coroutines.withTimeout(45_000) {
                        ru.bruce.dispatcherinbox.transcription.AudioTranscriber().transcribe(
                            java.io.File(voice.localPath),
                            if (provider == "openai") ru.bruce.dispatcherinbox.transcription.TranscriptionProvider.OPENAI
                                else ru.bruce.dispatcherinbox.transcription.TranscriptionProvider.OPENROUTER,
                            key,
                        )
                    } else ""
                } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                    "" // Распознавание необязательно: при его тайм-ауте сохраняем сам оригинал.
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ""
                }.let { transcript ->
                    if (transcript.isNotBlank()) {
                        text = transcript
                        json.put("text", transcript)
                        val output = journal.startWrite()
                        try { output.write(json.toString().toByteArray(Charsets.UTF_8)); journal.finishWrite(output) }
                        catch (error: Exception) { journal.failWrite(output); throw error }
                    }
                }
            }
            container.inboxRepository.save(text, drafts, source, captureId = captureId, scheduleSync = false)
            // Локальная база уже владеет оригиналами; не блокируем исполнитель WorkManager.
            CaptureSaveProbe.beforeScheduling(captureId)
            container.syncScheduler.scheduleAfterCapture()
            journal.delete()
            CaptureOutbox.clearFailure(applicationContext, captureId)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            CaptureOutbox.fail(applicationContext, captureId, error)
            runCatching { showFailure(source, captureId) }
            Result.failure()
        }
    }

    private fun showFailure(source: String, captureId: String) {
        val manager = applicationContext.getSystemService(android.app.NotificationManager::class.java)
        val channel = "capture-save-errors"
        manager.createNotificationChannel(android.app.NotificationChannel(channel, "Сохранение записи", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = android.app.PendingIntent.getActivity(
            applicationContext, captureId.hashCode(),
            android.content.Intent(applicationContext, if (source == ru.bruce.dispatcherinbox.data.InboxSource.ASSISTANT) ru.bruce.dispatcherinbox.assistant.AssistantEntryActivity::class.java else ru.bruce.dispatcherinbox.MainActivity::class.java)
                .setAction(android.content.Intent.ACTION_ASSIST).putExtra("destination", "capture"),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            manager.notify(captureId.hashCode(), NotificationCompat.Builder(applicationContext, channel)
                .setSmallIcon(ru.bruce.dispatcherinbox.R.drawable.ic_quick_capture_tile)
                .setContentTitle("Catching · диктовка требует внимания")
                .setContentText("Не удалось закончить обработку. Откройте Catching и повторите сохранение")
                .setContentIntent(open).setAutoCancel(true).build())
        }
    }

    companion object {
        const val KEY_SOURCE = "source"
        const val KEY_CAPTURE_ID = "captureId"

        private fun workName(captureId: String) = "capture-save-$captureId"

        suspend fun recover(context: Context) {
            val manager = WorkManager.getInstance(context)
            for (source in CaptureOutbox.sources) for (id in CaptureOutbox.jobs(context, source)) {
                if (id in CaptureOutbox.failed(context, source)) continue
                try {
                    val previous = manager.getWorkInfosForUniqueWorkFlow(workName(id)).first()
                    if (previous.any { !it.state.isFinished }) continue
                    if (previous.any { it.state == WorkInfo.State.FAILED }) CaptureOutbox.noteFailure(id)
                    else enqueue(context, source, id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    CaptureOutbox.fail(context, id, error)
                }
            }
        }

        suspend fun enqueue(context: Context, source: String, captureId: String, retry: Boolean = false) =
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            // При повторе после ошибки rename мог уже пройти, а fsync каталога — нет.
            check(CaptureOutbox.pending(context, source, captureId).baseFile.isFile) { "Задание диктовки не найдено" }
            DurableFiles.syncDirectory(context.filesDir)
            val request = androidx.work.OneTimeWorkRequestBuilder<CaptureSaveWorker>()
                .setInputData(androidx.work.workDataOf(KEY_SOURCE to source, KEY_CAPTURE_ID to captureId)).build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(workName(captureId), if (retry) androidx.work.ExistingWorkPolicy.REPLACE else androidx.work.ExistingWorkPolicy.KEEP, request).await()
        }
    }
}
