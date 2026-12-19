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
import org.junit.Assert.*
import org.junit.Test
import ru.bruce.dispatcherinbox.assistant.AssistantEntryActivity
import ru.bruce.dispatcherinbox.ui.capture.CaptureViewModel
import java.io.File

class RecordingLifecycleTest {
    @Test fun cancelKeepsTextCreatesNoQueueRowAndOldNotificationCannotCancelNextRecording() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        val device = UiDevice.getInstance(instrumentation)
        container.settingsRepository.setAutoSync(false)
        val marker = "cancel-${System.nanoTime()}"
        val intent = Intent(context, AssistantEntryActivity::class.java).setAction(Intent.ACTION_ASSIST)
        ActivityScenario.launch<AssistantEntryActivity>(intent).use { scenario ->
            lateinit var model: CaptureViewModel
            scenario.onActivity { activity ->
                model = ViewModelProvider(activity)[CaptureViewModel::class.java]
                model.setText(marker)
                model.addAttachment(Uri.parse("content://ru.bruce.dispatcherinbox.test.originals/original"))
            }
            withTimeout(10000) { model.state.first { it.attachments.size == 1 && !it.isBusy } }
            scenario.onActivity { model.startRecording() }
            withTimeout(10000) { model.state.first { it.isRecording } }
            assertTrue(device.wait(Until.hasObject(By.text("Отменить запись")), 5000))
            val notifications = context.getSystemService(NotificationManager::class.java).activeNotifications
            val active = notifications.first { it.notification.extras.getString("android.title") == "Catching · Идёт запись" }
            assertEquals("Отменить запись", active.notification.actions[1].title)
            val staleCancel = active.notification.actions[1].actionIntent
            val voiceFile = File(CaptureOutbox.read(CaptureOutbox.draft(context, "assistant")).getString("rawVoicePath"))
            // Закрытие панели не останавливает микрофон; после возврата отменяем с экрана.
            scenario.onActivity { it.finish() }
            ActivityScenario.launch<AssistantEntryActivity>(intent).use { returned ->
                returned.onActivity { model = ViewModelProvider(it)[CaptureViewModel::class.java] }
                assertTrue(device.wait(Until.hasObject(By.text("Отменить запись")), 5000))
                device.findObject(By.text("Отменить запись")).click()
                withTimeout(10000) { model.state.first { !it.isRecording && !it.isBusy && it.statusMessage?.contains("Запись отменена") == true } }
                assertFalse("Временная диктовка не удалена", voiceFile.exists())
                assertEquals(marker, model.state.value.text)
                assertEquals(1, model.state.value.attachments.size)
                assertTrue(File(model.state.value.attachments.single().localPath).exists())
                assertFalse(container.dao.observeAll().first().any { it.item.text == marker })

                returned.onActivity { model.startRecording() }
                withTimeout(10000) { model.state.first { it.isRecording } }
                staleCancel.send()
                kotlinx.coroutines.delay(500)
                assertTrue("Устаревшая команда затронула следующую запись", model.state.value.isRecording)
                returned.onActivity { model.cancelRecording() }
                withTimeout(10000) { model.state.first { !it.isRecording && !it.isBusy } }
                assertEquals(1, model.state.value.attachments.size)
                assertFalse(container.dao.observeAll().first().any { it.item.text == marker })
                // Очищаем только собственные тестовые данные, уже после всех проверок сохранности.
                returned.onActivity { model.removeAttachment(model.state.value.attachments.single()); model.setText("") }
                withTimeout(5000) { model.state.first { it.attachments.isEmpty() && it.text.isEmpty() } }
            }
        }
    }

    @Test fun voiceAndOptionalFileSurviveRecreateScreenOffAndHandoffBeforeSlowCommit() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        val device = UiDevice.getInstance(instrumentation)
        val dir = File(context.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setDriveAccount("")
        container.settingsRepository.setAssistantOpenMode("voice")
        container.settingsRepository.setAutoStartAssistantRecording(false)
        val marker = "lifecycle-${System.nanoTime()}"
        val intent = Intent(context, AssistantEntryActivity::class.java).setAction(Intent.ACTION_ASSIST)
        val closedAt = java.util.concurrent.atomic.AtomicLong(0)
        lateinit var model: CaptureViewModel
        ActivityScenario.launch<AssistantEntryActivity>(intent).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись")), 10000))
            scenario.onActivity { model = ViewModelProvider(it)[CaptureViewModel::class.java] }
            device.waitForIdle()
            assertTrue(device.takeScreenshot(File(dir, "lifecycle-idle.png")))
            val idleTop = device.findObject(By.desc("Закрыть ассистент")).visibleBounds.top
            scenario.onActivity { model.startRecording() }
            val recordingWindowStart = SystemClock.elapsedRealtime()
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 10000))
            device.waitForIdle()
            val recordingTop = device.findObject(By.desc("Закрыть ассистент")).visibleBounds.top
            assertTrue("Высота панели изменилась при старте записи", kotlin.math.abs(idleTop - recordingTop) <= 4)
            assertTrue("Файл недоступен во время записи", device.findObject(By.text("Файл")).isEnabled)
            assertTrue(device.takeScreenshot(File(dir, "lifecycle-recording.png")))
            withTimeout(10000) {
                while (context.getSystemService(NotificationManager::class.java).activeNotifications.none {
                    it.notification.extras.getString("android.title") == "Catching · Идёт запись"
                }) kotlinx.coroutines.delay(20)
            }
            scenario.recreate()
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 10000))
            scenario.onActivity { model = ViewModelProvider(it)[CaptureViewModel::class.java] }
            scenario.onActivity { activity ->
                activity.lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_DESTROY) closedAt.set(SystemClock.elapsedRealtime())
                })
            }
            val secondsBefore = model.state.value.recordingSeconds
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
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 10000))
            assertTrue("Во время записи нельзя открыть ввод текста", device.findObject(By.text("Текст")).isEnabled)
            device.findObject(By.text("Текст")).click()
            val textInput = checkNotNull(device.wait(Until.findObject(
                By.pkg(context.packageName).clazz("android.widget.EditText").focused(true).enabled(true)), 5000))
            textInput.text = marker
            assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName).text(marker)), 5000))
            assertTrue(device.takeScreenshot(File(dir, "lifecycle-recording-with-keyboard.png")))
            val secondsBeforeKeyboard = model.state.value.recordingSeconds
            Thread.sleep(1200)
            device.pressBack()
            withTimeout(5000) { model.state.first { it.isRecording && it.text == marker && it.recordingSeconds > secondsBeforeKeyboard } }
            // Настоящий ContentProvider и копирование байтов при работающем MediaRecorder.
            scenario.onActivity { model.addAttachment(Uri.parse("content://ru.bruce.dispatcherinbox.test.originals/original")) }
            withTimeout(10000) { model.state.first { it.isRecording && !it.isBusy && it.attachments.size == 1 } }
            assertTrue(device.takeScreenshot(File(dir, "lifecycle-recording-with-file.png")))
            val release = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<String>()
            CaptureSaveProbe.beforeCopy = { id -> entered.complete(id); release.await() }
            val recordingWindowStop = SystemClock.elapsedRealtime()
            scenario.onActivity { model.stopRecordingAndSave(); model.stopRecordingAndSave() }
            val visibleSavedAt: Long
            try {
                assertNotNull("Нет зелёной галочки принятой, но ещё не сохранённой диктовки",
                    device.wait(Until.findObject(By.desc("Принято · сохраним и отправим")), 3000))
                visibleSavedAt = SystemClock.elapsedRealtime()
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
            lateinit var model: CaptureViewModel
            ActivityScenario.launch<AssistantEntryActivity>(intent).use { panel ->
                panel.onActivity {
                    model = ViewModelProvider(it)[CaptureViewModel::class.java]
                    model.setText(marker); model.startRecording()
                }
                withTimeout(7000) { model.state.first { it.isRecording && it.recordingSeconds >= 1 } }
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
                        val failed = withTimeout(7000) { model.state.first { it.isError && !it.isBusy } }
                        assertEquals(original.absolutePath, failed.attachments.single().localPath)
                        assertFalse(sealed.exists())
                    } else {
                        withTimeout(10000) { model.state.first { id in it.failedSaves } }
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
                        val failed = withTimeout(7000) { model.state.first { it.isError && !it.isBusy } }
                        assertFalse(failed.localCommitted || failed.handedOff)
                        assertFalse(device.hasObject(By.desc("Принято · сохраним и отправим")))
                        assertEquals(Lifecycle.State.RESUMED, panel.state)
                    } else assertTrue(device.wait(Until.gone(By.desc("Закрыть ассистент")), 5000))
                    withTimeout(5000) {
                        val notifications = ctx.getSystemService(NotificationManager::class.java)
                        while (notifications.activeNotifications.any { it.id == 41 }) kotlinx.coroutines.delay(20)
                    }
                    DirectorySyncProbe.beforeSync = {}
                    CaptureSaveProbe.beforeScheduling = {}
                    when (stage) {
                        "staging" -> panel.onActivity { model.save(); model.save() }
                        "renamed" -> checkNotNull(device.wait(Until.findObject(By.text("Повторить сохранение диктовки")), 5000)).click()
                        else -> ActivityScenario.launch<AssistantEntryActivity>(intent).use {
                            checkNotNull(device.wait(Until.findObject(By.text("Повторить сохранение диктовки")), 5000)).click()
                        }
                    }
                    val row = withTimeout(10000) { container.dao.observeAll().first { rows -> rows.any { it.item.id == id } } }
                        .single { it.item.text == marker }
                    assertEquals("queued", row.item.status)
                    assertNull(row.item.remoteId)
                    assertTrue(File(row.attachments.single().localPath).length() > 0)
                    if (stage == "transport") {
                        withTimeout(10000) { while (sealed.exists()) kotlinx.coroutines.delay(30) }
                        assertEquals(previouslySaved!!.attachments, row.attachments)
                    }
                    if (stage == "staging") assertTrue(device.wait(Until.gone(By.desc("Закрыть ассистент")), 5000))
                } finally {
                    DirectorySyncProbe.beforeSync = {}
                    CaptureSaveProbe.beforeScheduling = {}
                    if (sidecar.isDirectory) sidecar.delete()
                }
            }
        }
    }

    /** Барьер действует только в этом процессе. Штатный следующий этап CI выполняет am force-stop. */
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
                if (current == id) { entered.complete(Unit); kotlinx.coroutines.awaitCancellation() }
            }
            panel.onActivity { model.stopRecordingAndSave(); model.stopRecordingAndSave() }
            withTimeout(10000) { entered.await() }
            val payload = CaptureOutbox.read(CaptureOutbox.pending(ctx, "assistant", id))
            val bytes = File(payload.getJSONArray("attachments").getJSONObject(0).getString("path")).readBytes()
            assertTrue(bytes.isNotEmpty())
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertTrue(device.wait(Until.gone(By.desc("Закрыть ассистент")), 5000))
            assertNull(container.dao.getById(id))
            assertTrue(ctx.getSharedPreferences("ожидающая-диктовка", 0).edit().putString("id", id)
                .putString("marker", marker).putString("sha256", digest).putInt("pid", android.os.Process.myPid()).commit())
        }
    }

}
