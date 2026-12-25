package ru.bruce.dispatcherinbox

import android.app.NotificationManager
import ru.bruce.dispatcherinbox.capture.CaptureSaveProbe
import ru.bruce.dispatcherinbox.capture.CaptureOutbox
import ru.bruce.dispatcherinbox.data.DirectorySyncProbe
import kotlinx.coroutines.CompletableDeferred
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import ru.bruce.dispatcherinbox.assistant.AssistantEntryActivity
import ru.bruce.dispatcherinbox.ui.capture.CaptureViewModel
import ru.bruce.dispatcherinbox.ui.capture.CaptureUiState
import java.io.File

/** Leave the seed to the dedicated, guarded process-stop instrumentation. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class CaptureRestartSeed

class RecordingLifecycleTest {
    companion object {
        // A rooted deferred keeps the suspended worker and its future reachable until the OS kills
        // this instrumentation process. A bare awaitCancellation() has no such external owner.
        private val holdRestartWorker = CompletableDeferred<Unit>()
    }

    private suspend fun awaitCapture(
        phase: String, model: CaptureViewModel, timeout: Long = 10000,
        predicate: (CaptureUiState) -> Boolean,
    ): CaptureUiState {
        android.util.Log.i("CatchingLifecycleTest", phase)
        return withTimeoutOrNull(timeout) { model.state.first { predicate(it) } }
            ?: model.state.value.let { observed ->
                error("$phase: запись=${observed.isRecording}, ожидание=${observed.isBusy}, " +
                    "ошибка=${observed.isError}, файлов=${observed.attachments.size}, " +
                    "ошибок сохранения=${observed.failedSaves.size}, принято=${observed.handedOff}")
            }
    }

    private suspend fun awaitClosed(phase: String, panel: ActivityScenario<AssistantEntryActivity>) {
        assertTrue("$phase: Activity не завершилась",
            withTimeoutOrNull(5000) {
                while (panel.state != Lifecycle.State.DESTROYED) kotlinx.coroutines.delay(30)
                true
            } == true)
    }

    @Test fun cancelKeepsTextCreatesNoQueueRowAndOldNotificationCannotCancelNextRecording() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        val device = UiDevice.getInstance(instrumentation)
        val notifications = context.getSystemService(NotificationManager::class.java)
        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setAssistantOpenMode("voice")
        container.settingsRepository.setAutoStartAssistantRecording(false)
        val marker = "cancel-${System.nanoTime()}"
        val intent = Intent(context, AssistantEntryActivity::class.java).setAction(Intent.ACTION_ASSIST)
        suspend fun notification(phase: String, previous: android.app.PendingIntent? = null): android.app.PendingIntent {
            android.util.Log.i("CatchingLifecycleTest", phase)
            return checkNotNull(withTimeoutOrNull(5000) {
                while (true) {
                    val action = notifications.activeNotifications
                        .firstOrNull { it.id == 41 && it.notification.extras.getString("android.title") == "Catching · Идёт запись" }
                        ?.notification?.actions?.singleOrNull { it.title == "Отменить запись" }
                    if (action != null && action.actionIntent != previous) return@withTimeoutOrNull action.actionIntent
                    kotlinx.coroutines.delay(30)
                }
                @Suppress("UNREACHABLE_CODE") null
            }) { "$phase: нет нужной новой команды отмены" }
        }

        ActivityScenario.launch<AssistantEntryActivity>(intent).use { scenario ->
            lateinit var model: CaptureViewModel
            scenario.onActivity { activity ->
                model = checkNotNull(activity.captureModel)
                model.setText(marker)
                model.addAttachment(Uri.parse("content://ru.bruce.dispatcherinbox.test.originals/original"))
            }
            awaitCapture("отмена: подготовлен собственный файл", model) { it.text == marker && it.attachments.size == 1 && !it.isBusy }
            scenario.onActivity { model.startRecording() }
            awaitCapture("отмена: первый старт записи", model) { it.isRecording }
            val staleCancel = notification("отмена: уведомление первой записи")
            val draft = CaptureOutbox.read(CaptureOutbox.draft(context, "assistant"))
            val voiceFile = File(draft.getString("rawVoicePath"))
            // Закрытие панели не останавливает микрофон; после возврата отменяем с экрана.
            checkNotNull(device.wait(Until.findObject(By.desc("Закрыть ассистент")), 5000)).click()
            awaitClosed("отмена: первая панель", scenario)
            assertTrue("Закрытие панели остановило диктовку", model.state.value.isRecording)
            ActivityScenario.launch<AssistantEntryActivity>(intent).use { returned ->
                lateinit var active: CaptureViewModel
                returned.onActivity { active = checkNotNull(it.captureModel) }
                awaitCapture("отмена: возврат к той же диктовке", active) { it.isRecording && it.text == marker }
                val cancelButton = checkNotNull(device.wait(Until.findObject(By.text("Отменить запись")), 5000)) {
                    "отмена: кнопка недоступна на возвращённой панели"
                }
                cancelButton.click()
                awaitCapture("отмена: команда с панели принята", active) {
                    !it.isRecording && !it.isBusy && !it.isError && it.statusMessage?.contains("Запись отменена") == true
                }
                assertFalse("Временная диктовка не удалена", voiceFile.exists())
                assertEquals(marker, active.state.value.text)
                assertEquals(1, active.state.value.attachments.size)
                assertArrayEquals(byteArrayOf(0, 1, -1, 10, 42), File(active.state.value.attachments.single().localPath).readBytes())
                assertNull(container.dao.getById(draft.getString("captureId")))
                assertFalse(container.dao.observeAll().first().any { it.item.text == marker })

                returned.onActivity { active.startRecording() }
                awaitCapture("отмена: второй старт записи", active) { it.isRecording }
                val freshCancel = notification("отмена: уведомление второй записи", staleCancel)
                val secondDraft = CaptureOutbox.read(CaptureOutbox.draft(context, "assistant"))
                val secondVoice = File(secondDraft.getString("rawVoicePath"))
                val beforeStale = active.state.value.recordingSeconds
                staleCancel.send()
                awaitCapture("отмена: устаревшая команда не остановила вторую запись", active) {
                    it.isRecording && it.recordingSeconds > beforeStale
                }
                freshCancel.send()
                awaitCapture("отмена: актуальная команда уведомления принята", active) {
                    !it.isRecording && !it.isBusy && !it.isError && it.statusMessage?.contains("Запись отменена") == true
                }
                assertFalse("Временная вторая диктовка не удалена", secondVoice.exists())
                assertEquals(1, active.state.value.attachments.size)
                assertNull(container.dao.getById(secondDraft.getString("captureId")))
                assertFalse(container.dao.observeAll().first().any { it.item.text == marker })
                returned.onActivity { active.removeAttachment(active.state.value.attachments.single()); active.setText("") }
                awaitCapture("отмена: очистка собственной фикстуры", active, 5000) { it.attachments.isEmpty() && it.text.isEmpty() }
            }
        }
    }

    @Test fun voiceAndOptionalFileSurviveRecreateScreenOffAndHandoffBeforeSlowCommit() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        val device = UiDevice.getInstance(instrumentation)
        val dir = File(context.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
        val phaseFile = File(dir, "lifecycle-phases.txt")
        phaseFile.writeText("Фазы сценария Android AVD: elapsed/uptime в миллисекундах от начала теста.\n")
        val testElapsed = SystemClock.elapsedRealtime()
        val testUptime = SystemClock.uptimeMillis()
        fun phase(name: String) {
            val text = "$name elapsed=${SystemClock.elapsedRealtime() - testElapsed} uptime=${SystemClock.uptimeMillis() - testUptime}"
            phaseFile.appendText("$text\n")
            android.util.Log.i("CatchingLifecyclePhase", text)
        }

        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setDriveAccount("")
        container.settingsRepository.setAssistantOpenMode("voice")
        container.settingsRepository.setAutoStartAssistantRecording(false)
        val marker = "lifecycle-${System.nanoTime()}"
        val intent = Intent(context, AssistantEntryActivity::class.java).setAction(Intent.ACTION_ASSIST)
        val closedAt = java.util.concurrent.atomic.AtomicLong(0)
        lateinit var model: CaptureViewModel
        phase("activity-launch")
        ActivityScenario.launch<AssistantEntryActivity>(intent).use { scenario ->
            phase("activity-ready")
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись")), 10000))
            scenario.onActivity { model = ViewModelProvider(it)[CaptureViewModel::class.java] }
            device.waitForIdle()
            assertTrue(device.takeScreenshot(File(dir, "lifecycle-idle.png")))
            val density = context.resources.displayMetrics.density
            fun compactMeterBounds(): android.graphics.Rect {
                val meter = checkNotNull(device.wait(Until.findObject(By.desc("Уровень микрофона")), 5000))
                val bounds = meter.visibleBounds
                assertTrue("Компактный индикатор шире 122dp: $bounds",
                    bounds.width() / density in 116f..122f)
                assertTrue("Компактный индикатор выше 26dp: $bounds",
                    bounds.height() / density in 22f..26f)
                return bounds
            }
            val idleMeterBounds = compactMeterBounds()
            val idleTop = device.findObject(By.desc("Закрыть ассистент")).visibleBounds.top
            phase("start-request")
            scenario.onActivity { model.startRecording() }
            val recordingWindowStart = SystemClock.elapsedRealtime()
            phase("start-returned")
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 10000))
            phase("wait-idle-start")
            device.waitForIdle()
            phase("wait-idle-returned")
            val recordingMeterBounds = compactMeterBounds()
            assertEquals("Размер голосовой полосы изменился при старте", idleMeterBounds.width(), recordingMeterBounds.width())
            assertEquals("Высота голосовой полосы изменилась при старте", idleMeterBounds.height(), recordingMeterBounds.height())
            val recordingTop = device.findObject(By.desc("Закрыть ассистент")).visibleBounds.top
            assertTrue("Высота панели изменилась при старте записи", kotlin.math.abs(idleTop - recordingTop) <= 4)
            assertTrue("Файл недоступен во время записи", device.findObject(By.text("Файл")).isEnabled)
            assertTrue(device.takeScreenshot(File(dir, "lifecycle-recording.png")))
            withTimeout(10000) {
                while (context.getSystemService(NotificationManager::class.java).activeNotifications.none {
                    it.notification.extras.getString("android.title") == "Catching · Идёт запись"
                }) kotlinx.coroutines.delay(20)
            }
            phase("recreate-start")
            scenario.recreate()
            phase("recreate-returned")
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 10000))
            scenario.onActivity { model = ViewModelProvider(it)[CaptureViewModel::class.java] }
            scenario.onActivity { activity ->
                activity.lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_DESTROY) closedAt.set(SystemClock.elapsedRealtime())
                })
            }
            val secondsBefore = model.state.value.recordingSeconds
            phase("screen-off-start")
            scenario.moveToState(Lifecycle.State.CREATED)
            try {
                device.sleep()
                Thread.sleep(1500)
            } finally {
                device.wakeUp()
                device.executeShellCommand("wm dismiss-keyguard")
                scenario.moveToState(Lifecycle.State.RESUMED)
            }
            withTimeout(10000) { model.state.first { it.isRecording && it.recordingSeconds > secondsBefore } }
            phase("screen-on-recording")
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 10000))
            assertTrue("Во время записи нельзя открыть ввод текста", device.findObject(By.text("Текст")).isEnabled)
            phase("keyboard-request")
            device.findObject(By.text("Текст")).click()
            val textInput = checkNotNull(device.wait(Until.findObject(
                By.pkg(context.packageName).clazz("android.widget.EditText").focused(true).enabled(true)), 5000))
            phase("keyboard-focused")
            textInput.text = marker
            assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName).text(marker)), 5000))
            assertTrue(device.takeScreenshot(File(dir, "lifecycle-recording-with-keyboard.png")))
            val secondsBeforeKeyboard = model.state.value.recordingSeconds
            Thread.sleep(1200)
            phase("keyboard-close-request")
            device.pressBack()
            withTimeout(5000) { model.state.first { it.isRecording && it.text == marker && it.recordingSeconds > secondsBeforeKeyboard } }
            phase("keyboard-closed")
            // Настоящий ContentProvider и копирование байтов при работающем MediaRecorder.
            scenario.onActivity { model.addAttachment(Uri.parse("content://ru.bruce.dispatcherinbox.test.originals/original")) }
            withTimeout(10000) { model.state.first { it.isRecording && !it.isBusy && it.attachments.size == 1 } }
            phase("file-staged")
            assertTrue(device.takeScreenshot(File(dir, "lifecycle-recording-with-file.png")))
            phase("file-screenshot")
            val release = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<String>()
            CaptureSaveProbe.beforeCopy = { id -> entered.complete(id); release.await() }
            val recordingWindowStop = SystemClock.elapsedRealtime()
            var stopCommandOnMain = 0L
            scenario.onActivity {
                stopCommandOnMain = SystemClock.elapsedRealtime()
                model.stopRecordingAndSave(); model.stopRecordingAndSave()
            }
            phase("stop-returned mainDispatchMs=${stopCommandOnMain - recordingWindowStop}")
            val visibleSavedAt: Long
            try {
                assertNotNull("Нет зелёной галочки принятой, но ещё не сохранённой диктовки",
                    device.wait(Until.findObject(By.desc("Принято · сохраним и отправим")), 3000))
                visibleSavedAt = SystemClock.elapsedRealtime()
                phase("handoff-visible")
                assertFalse(model.state.value.localCommitted)
                assertFalse(device.hasObject(By.text("Отправлено")))
                assertTrue(device.takeScreenshot(File(dir, "lifecycle-handoff.png")))
                assertTrue(device.wait(Until.gone(By.desc("Закрыть ассистент")), 4000))
                withTimeout(5000) {
                    while (closedAt.get() == 0L) kotlinx.coroutines.delay(30)
                }
                val id = withTimeout(10000) { entered.await() }
                assertTrue(CaptureOutbox.pending(context, "assistant", id).baseFile.isFile)
                assertNull("Проверка должна действительно задержать локальную запись", container.dao.getById(id))
                assertEquals(Lifecycle.State.DESTROYED, scenario.state)
                // Следующая диктовка и её отмена не могут изменить задание остановленной диктовки.
                ActivityScenario.launch<AssistantEntryActivity>(intent).use { next ->
                    lateinit var other: CaptureViewModel
                    next.onActivity { other = ViewModelProvider(it)[CaptureViewModel::class.java]; other.startRecording() }
                    withTimeout(5000) { other.state.first { it.isRecording } }
                    next.onActivity { other.cancelRecording() }
                    withTimeout(5000) { other.state.first { !it.isRecording && !it.isBusy } }
                    assertFalse("От отменённой пустой диктовки остался черновик", CaptureOutbox.draft(context, "assistant").baseFile.exists())
                }
                assertTrue(CaptureOutbox.pending(context, "assistant", id).baseFile.isFile)
            } finally { CaptureSaveProbe.beforeCopy = {}; release.complete(Unit) }
            val saved = withTimeout(10000) {
                container.dao.observeAll().first { entries -> entries.any { it.item.text == marker } }.single { it.item.text == marker }
            }
            phase("room-commit-observed")
            assertEquals(2, saved.attachments.size)
            assertEquals(1, saved.attachments.count { it.mimeType == "audio/mp4" })
            assertTrue(saved.attachments.single { it.mimeType == "audio/mp4" }.sizeBytes > 0)
            val original = saved.attachments.single { it.mimeType != "audio/mp4" }
            assertArrayEquals(byteArrayOf(0, 1, -1, 10, 42), File(original.localPath).readBytes())
            assertEquals("queued", saved.item.status)
            assertNull(saved.item.remoteId)
            val closeDelay = closedAt.get() - visibleSavedAt
            assertTrue("Подтверждение не удерживалось примерно секунду: ${closeDelay}мс", closeDelay in 900..3000)
            assertEquals(1, container.dao.observeAll().first().count { it.item.text == marker })
            val voice = saved.attachments.single { it.mimeType == "audio/mp4" }
            val retriever = android.media.MediaMetadataRetriever()
            val recordedMillis = try {
                retriever.setDataSource(voice.localPath)
                checkNotNull(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
            } finally { retriever.release() }
            val wallWindowMillis = recordingWindowStop - recordingWindowStart
            val recorderMillis = checkNotNull(model.lastRecorderDurationMs)
            phase("duration audio=$recordedMillis recorder=$recorderMillis wall=$wallWindowMillis")
            assertTrue("Длительность M4A расходится с фактическим интервалом MediaRecorder: audio=$recordedMillis recorder=$recorderMillis wall=$wallWindowMillis",
                kotlin.math.abs(recordedMillis - recorderMillis) <= 700)
            File(dir, "lifecycle-measurements.txt").writeText(
                "Источник: Android AVD, не физический телефон и не защищённая PIN-блокировка.\n" +
                "idleHeaderTopPx=$idleTop recordingHeaderTopPx=$recordingTop\n" +
                "Экран выключен 1500мс; запись продолжилась после recreate/background.\n" +
                "m4aDurationMs=$recordedMillis mediaRecorderStartToStopMs=$recorderMillis wallRecordingWindowMs=$wallWindowMillis toleranceMs=700 wallMinusRecorderMs=${wallWindowMillis - recorderMillis}\n" +
                "visibleConfirmationToClosedMs=$closeDelay originals=${saved.attachments.size} originalBytes=${saved.attachments.sumOf { it.sizeBytes }}\n" +
                "Панель закрылась при удержанном копировании; после снятия барьера один LOCAL commit, status=queued; настоящий Drive не проверялся.\n")
        }
    }
    @Test fun newAssistantIntentReplacesClosingSurfaceOfAcceptedCapture() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        val device = UiDevice.getInstance(instrumentation)
        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setAssistantOpenMode("voice")
        container.settingsRepository.setAutoStartAssistantRecording(false)
        val marker = "повтор-вызова-${System.nanoTime()}"
        val intent = Intent(context, AssistantEntryActivity::class.java).setAction(Intent.ACTION_ASSIST)
        ActivityScenario.launch<AssistantEntryActivity>(intent).use { panel ->
            lateinit var previous: CaptureViewModel
            panel.onActivity {
                previous = checkNotNull(it.captureModel)
                previous.setText(marker)
                previous.save()
            }
            awaitCapture("повтор вызова: прежняя запись сохранена", previous) { it.localCommitted }
            lateinit var current: CaptureViewModel
            panel.onActivity {
                // Activity singleTop уже существует; доставляем новый вызов до завершения анимации.
                instrumentation.callActivityOnNewIntent(it, intent)
                current = checkNotNull(it.captureModel)
            }
            assertNotSame(previous, current)
            awaitCapture("повтор вызова: независимая пустая панель", current) {
                it.assistantOpenMode == "voice" && !it.localCommitted && !it.handedOff && it.text.isEmpty()
            }
            val shortClose = withTimeoutOrNull(2200) {
                while (panel.state != Lifecycle.State.DESTROYED) kotlinx.coroutines.delay(30)
                true
            }
            assertNull("Закрытие прежней панели закрыло и новый вызов", shortClose)
            assertTrue(device.wait(Until.hasObject(By.desc("Закрыть ассистент")), 5000))
            assertEquals(1, container.dao.observeAll().first().count { it.item.text == marker })
        }
    }

    @Test fun directoryOrErrorMarkerFailureRetainsAudioAndAllowsRetry() = runBlocking<Unit> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val container = (ctx.applicationContext as DispatcherApplication).container
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val intent = Intent(ctx, AssistantEntryActivity::class.java).setAction(Intent.ACTION_ASSIST)
        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setAssistantOpenMode("voice")
        container.settingsRepository.setAutoStartAssistantRecording(false)
        for (stage in listOf("staging", "renamed", "committing", "transport")) {
            val marker = "ошибка-$stage-${System.nanoTime()}"
            android.util.Log.i("CatchingLifecycleTest", "сбой $stage: открыть панель")
            lateinit var model: CaptureViewModel
            ActivityScenario.launch<AssistantEntryActivity>(intent).use { panel ->
                panel.onActivity {
                    model = checkNotNull(it.captureModel)
                    model.setText(marker); model.startRecording()
                }
                awaitCapture("сбой $stage: началась запись", model, 7000) { it.isRecording && it.recordingSeconds >= 1 }
                val draft = CaptureOutbox.read(CaptureOutbox.draft(ctx, "assistant"))
                val id = draft.getString("captureId")
                val original = File(draft.getString("rawVoicePath"))
                val sealed = CaptureOutbox.pending(ctx, "assistant", id).baseFile
                val sidecar = File(ctx.filesDir, "capture-save-failed-$id")
                // Путь ошибки занят каталогом: фактическая запись файла-маркера невозможна.
                assertTrue(sidecar.mkdir())
                DirectorySyncProbe.beforeSync = { directory ->
                    val failing = when (stage) {
                        "staging" -> directory.name == "inbox-staging"
                        "renamed" -> directory == ctx.filesDir && sealed.isFile
                        "committing" -> directory.name == id && directory.parentFile?.name == "inbox-items"
                        else -> false
                    }
                    if (failing) throw java.io.IOException("Сбой синхронизации каталога $stage")
                }
                if (stage == "transport") CaptureSaveProbe.beforeScheduling = { current ->
                    if (current == id) throw java.io.IOException("Проверка отказа постановки отправки")
                }
                try {
                    panel.onActivity { model.stopRecordingAndSave() }
                    if (stage == "staging") {
                        val failed = awaitCapture("сбой $stage: черновик доступен", model, 7000) { it.isError && !it.isBusy }
                        assertEquals(original.absolutePath, failed.attachments.single().localPath)
                        assertFalse(sealed.exists())
                    } else {
                        awaitCapture("сбой $stage: точное задание в списке ошибок", model) { id in it.failedSaves }
                        assertTrue(sealed.isFile)
                    }
                    assertTrue(sidecar.isDirectory)
                    val previouslySaved = container.dao.getById(id)
                    if (stage == "transport") {
                        val savedBeforeRetry = checkNotNull(previouslySaved)
                        assertTrue(File(savedBeforeRetry.attachments.single().localPath).length() > 0)
                        assertNull(savedBeforeRetry.item.remoteId)
                    } else {
                        assertTrue(original.length() > 0)
                        assertNull(previouslySaved)
                    }
                    if (stage == "staging" || stage == "renamed") {
                        val failed = awaitCapture("сбой $stage: черновик доступен", model, 7000) { it.isError && !it.isBusy }
                        assertFalse(failed.localCommitted || failed.handedOff)
                        assertFalse(device.hasObject(By.desc("Принято · сохраним и отправим")))
                        assertEquals(Lifecycle.State.RESUMED, panel.state)
                    } else awaitClosed("сбой $stage: после передачи", panel)
                    withTimeout(5000) {
                        val notifications = ctx.getSystemService(NotificationManager::class.java)
                        while (notifications.activeNotifications.any { it.id == 41 }) kotlinx.coroutines.delay(20)
                    }
                    DirectorySyncProbe.beforeSync = {}
                    CaptureSaveProbe.beforeScheduling = {}
                    when (stage) {
                        "staging" -> panel.onActivity { model.save(); model.save() }
                        "renamed" -> checkNotNull(device.wait(Until.findObject(By.text("Повторить сохранение диктовки")), 5000)) {
                            "сбой $stage: конкретная кнопка повтора отсутствует"
                        }.click()
                        else -> ActivityScenario.launch<AssistantEntryActivity>(intent).use { reopened ->
                            lateinit var fresh: CaptureViewModel
                            reopened.onActivity { fresh = checkNotNull(it.captureModel) }
                            assertNotSame("сбой $stage: повторный вызов оставил завершённую модель", model, fresh)
                            awaitCapture("сбой $stage: новая панель увидела точное задание", fresh) {
                                id in it.failedSaves && !it.handedOff && !it.localCommitted
                            }
                            checkNotNull(device.wait(Until.findObject(By.text("Повторить сохранение диктовки")), 5000)) {
                                "сбой $stage: в новой панели показано задание, но нет кнопки повтора"
                            }.click()
                        }
                    }
                    val row = withTimeout(10000) { container.dao.observeAll().first { rows -> rows.any { it.item.id == id } } }
                        .single { it.item.text == marker }
                    assertEquals("queued", row.item.status)
                    assertNull(row.item.remoteId)
                    assertTrue(File(row.attachments.single().localPath).length() > 0)
                    if (stage != "staging") {
                        assertTrue("сбой $stage: задание повтора не завершилось", withTimeoutOrNull(10000) {
                            while (sealed.exists()) kotlinx.coroutines.delay(30)
                            true
                        } == true)
                    }
                    if (stage == "transport") assertEquals(previouslySaved!!.attachments, row.attachments)
                    if (stage == "staging") assertTrue(device.wait(Until.gone(By.desc("Закрыть ассистент")), 5000))
                } finally {
                    DirectorySyncProbe.beforeSync = {}
                    CaptureSaveProbe.beforeScheduling = {}
                    if (sidecar.isDirectory) sidecar.delete()
                }
            }
        }
    }

    @Test fun manualCaptureCanRetryFailedSchedulingAfterLocalCommit() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        val device = UiDevice.getInstance(instrumentation)
        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setDefaultOpenMode("voice")
        val marker = "ручной-повтор-${System.nanoTime()}"
        val intent = Intent(context, LevelMeterTestActivity::class.java)
        ActivityScenario.launch<LevelMeterTestActivity>(intent).use { screen ->
            lateinit var model: CaptureViewModel
            screen.onActivity {
                model = it.model
                model.setText(marker)
                model.startRecording()
            }
            awaitCapture("ручной повтор: началась запись", model) { it.isRecording && it.recordingSeconds >= 1 }
            val id = CaptureOutbox.read(CaptureOutbox.draft(context, "manual")).getString("captureId")
            val pending = CaptureOutbox.pending(context, "manual", id).baseFile
            CaptureSaveProbe.beforeScheduling = { current ->
                if (current == id) throw java.io.IOException("Проверка сбоя отправки после ручного сохранения")
            }
            try {
                screen.onActivity { model.stopRecordingAndSave() }
                awaitCapture("ручной повтор: запись в Room, постановка не удалась", model) {
                    it.localCommitted && id in it.failedSaves && !it.isBusy
                }
                val saved = checkNotNull(container.dao.getById(id))
                assertEquals("queued", saved.item.status)
                assertNull(saved.item.remoteId)
                val original = saved.attachments.single()
                assertTrue(File(original.localPath).length() > 0)

                CaptureSaveProbe.beforeScheduling = {}
                checkNotNull(device.wait(Until.findObject(By.text("Повторить сохранение диктовки").enabled(true)), 5000)) {
                    "Ручной экран скрыл повтор после успешного локального сохранения"
                }.click()
                assertTrue("Повтор не снял обработанное задание", withTimeoutOrNull(10000) {
                    while (pending.exists()) kotlinx.coroutines.delay(30)
                    true
                } == true)
                val after = checkNotNull(container.dao.getById(id))
                assertEquals(saved.attachments, after.attachments)
                assertEquals("queued", after.item.status)
                assertNull(after.item.remoteId)
                assertEquals(1, container.dao.observeAll().first().count { it.item.text == marker })
                assertEquals(Lifecycle.State.RESUMED, screen.state)
            } finally { CaptureSaveProbe.beforeScheduling = {} }
        }
    }

    /** Барьер действует только в этом процессе. Штатный следующий этап CI выполняет am force-stop. */
    @CaptureRestartSeed
    @Test fun seedOfflineHandoffForProcessRestart() = runBlocking<Unit> {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val container = (ctx.applicationContext as DispatcherApplication).container
        val device = UiDevice.getInstance(inst)
        device.executeShellCommand("cmd connectivity airplane-mode enable")
        device.executeShellCommand("svc wifi disable")
        val connectivity = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        withTimeout(20000) { while (connectivity.activeNetwork != null) kotlinx.coroutines.delay(100) }
        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setAssistantOpenMode("voice")
        container.settingsRepository.setAutoStartAssistantRecording(false)
        val marker = "остановка-процесса-${System.nanoTime()}"
        val intent = Intent(ctx, AssistantEntryActivity::class.java).setAction(Intent.ACTION_ASSIST)
        ActivityScenario.launch<AssistantEntryActivity>(intent).use { panel ->
            lateinit var model: CaptureViewModel
            panel.onActivity {
                model = ViewModelProvider(it)[CaptureViewModel::class.java]
                model.setText(marker); model.startRecording()
            }
            withTimeout(10000) { model.state.first { it.isRecording && it.recordingSeconds >= 2 } }
            val id = CaptureOutbox.read(CaptureOutbox.draft(ctx, "assistant")).getString("captureId")
            val entered = CompletableDeferred<Unit>()
            CaptureSaveProbe.beforeCopy = { current ->
                if (current == id) {
                    android.util.Log.i(CaptureRestartTrace.TAG, "phase=seed-worker-enter pid=${android.os.Process.myPid()}")
                    entered.complete(Unit)
                    try {
                        holdRestartWorker.await()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        android.util.Log.i(CaptureRestartTrace.TAG,
                            "phase=seed-worker-cancelled pid=${android.os.Process.myPid()} type=${cancelled.javaClass.simpleName}")
                        throw cancelled
                    }
                }
            }
            panel.onActivity { model.stopRecordingAndSave(); model.stopRecordingAndSave() }
            withTimeout(10000) { entered.await() }
            val workBeforeStop = withTimeout(5000) {
                androidx.work.WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow("capture-save-$id")
                    .first { works -> works.any { it.state == androidx.work.WorkInfo.State.RUNNING } }
                    .single { it.state == androidx.work.WorkInfo.State.RUNNING }
            }
            val payload = CaptureOutbox.read(CaptureOutbox.pending(ctx, "assistant", id))
            val bytes = File(payload.getJSONArray("attachments").getJSONObject(0).getString("path")).readBytes()
            assertTrue(bytes.isNotEmpty())
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertTrue(device.wait(Until.gone(By.desc("Закрыть ассистент")), 5000))
            assertNull(container.dao.getById(id))
            assertTrue(ctx.getSharedPreferences("ожидающая-диктовка", 0).edit().putString("id", id)
                .putString("marker", marker).putString("sha256", digest)
                .putString("workId", workBeforeStop.id.toString()).putInt("workAttempts", workBeforeStop.runAttemptCount)
                .putInt("pid", android.os.Process.myPid()).commit())
            CaptureRestartTrace.record(ctx, "seed-accepted", id)
        }
    }

}
