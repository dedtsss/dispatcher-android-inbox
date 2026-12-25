package ru.bruce.dispatcherinbox

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.provider.MediaStore
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import ru.bruce.dispatcherinbox.data.InboxStatus
import ru.bruce.dispatcherinbox.data.InboxType
import java.io.File
import java.util.regex.Pattern

/** Работает только с тестовыми файлами своего процесса на чистом AOSP-стенде без учётных записей. */
@SdkSuppress(minSdkVersion = 29)
class ComposerFilesDeviceTest {
    @get:org.junit.Rule val isolated: org.junit.rules.TestRule = EmulatorDraftFixture()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val app = (context.applicationContext as DispatcherApplication).container
    private val device = UiDevice.getInstance(instrumentation)
    private fun node(by: BySelector): UiObject2 = checkNotNull(device.wait(Until.findObject(by), 12000)) { "Не найдено: $by" }
    // DocumentsUI может заменить узел при перестройке списка. Нажимаем актуальное
    // видимое место, а не сохранённый UiObject2 после изменения его окна.
    private fun tapFresh(selector: BySelector, timeout: Long = 5000): Boolean {
        repeat(3) {
            val item = device.wait(Until.findObject(selector), timeout) ?: return false
            try {
                val r = item.visibleBounds
                if (r.width() > 0 && r.height() > 0) return device.click(r.centerX(), r.centerY())
            } catch (_: androidx.test.uiautomator.StaleObjectException) { }
        }
        return false
    }
    private fun shot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
        val image = File(dir, "editor-$name.png")
        assertTrue(device.takeScreenshot(image))
        // На некоторых AOSP shell не читает Android/data через FUSE. Только тестовые
        // кадры отдельно остаются в приватном каталоге отладочного приложения для run-as.
        image.copyTo(File(File(context.filesDir, "catching-ux-evidence").apply { mkdirs() }, image.name), overwrite = true)
    }
    private fun reveal(by: BySelector): UiObject2 {
        repeat(5) {
            device.findObject(by)?.let { obj -> if (obj.visibleBounds.height() > 0) return obj }
            device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 5,
                device.displayWidth / 2, device.displayHeight / 3, 18)
            device.waitForIdle(500)
        }
        return node(by)
    }
    private val mic get() = By.pkg(context.packageName).desc("Начать запись").enabled(true)

    @Test fun realPickerFourImagesRemoveOneThenRecordAndSaveOnce() = runBlocking<Unit> {
        app.settingsRepository.setDefaultOpenMode("voice")
        app.settingsRepository.setAutoSync(false)
        val marker = "ux" + System.currentTimeMillis()
        val files = mutableListOf<android.net.Uri>()
        val names = (1..4).map { "$marker-$it.png" }
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            for ((i, name) in names.withIndex()) {
                val uri = checkNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/" + marker)
                    }))
                files.add(uri)
                bitmap.eraseColor(intArrayOf(0xFF5544AA.toInt(), 0xFF008866.toInt(), 0xFFCC8800.toInt(), 0xFF3355BB.toInt())[i])
                context.contentResolver.openOutputStream(uri)!!.use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                node(By.text("Файл")).click()
                // Штатный DocumentsUI, не передача URI напрямую в модель экрана.
                // Отдельная папка гарантирует, что «Выбрать всё» никогда не захватит
                // другой файл, в том числе оставшийся в Downloads от предыдущего запуска.
                val roots = By.desc(Pattern.compile("(?i).*?(show roots|navigation drawer|корневые папки).*"))
                tapFresh(roots)
                tapFresh(By.text(Pattern.compile("(?i)downloads|загрузки")))
                assertTrue("Нет тестовой папки в системном проводнике",tapFresh(By.text(marker),12000))
                tapFresh(By.desc(Pattern.compile("(?i)list view|список|в виде списка")),1000)
                node(By.text(names[0]))
                // Штатная команда DocumentsUI (ввод с клавиатуры доступен на AOSP).
                device.pressKeyCode(android.view.KeyEvent.KEYCODE_A, android.view.KeyEvent.META_CTRL_ON)
                val accept = By.text(Pattern.compile("(?i)open|select|done|открыть|выбрать|готово"))
                val acceptId = By.res(Pattern.compile(".+:id/(action_menu_select|action_menu_open|button_select)"))
                fun acceptButton() = device.findObject(accept) ?: device.findObject(acceptId)
                if (device.wait(Until.findObject(accept), 1200) == null && acceptButton() == null) {
                    // На прошивках без поддержки клавиши выделяем сами четыре строки.
                    node(By.text(names[0])).longClick()
                    names.drop(1).forEach { node(By.text(it)).click() }
                }
                (acceptButton() ?: node(accept)).click()
                // Четыре действительных копирования с fsync на программном AOSP могут
                // длиться дольше стандартного ожидания отдельной кнопки.
                val four = By.text("Вложения: 4")
                device.wait(Until.findObject(four), 60000) ?: reveal(four)
                val density = context.resources.displayMetrics.density
                assertTrue(node(mic).visibleBounds.height() >= 47 * density)
                shot("4-files")
                reveal(By.text("Все вложения (4)")).click()
                node(By.descStartsWith("Убрать вложение 2:")).click()
                node(By.text("Вложения: 3"))
                node(By.text("Закрыть список")).click()
                scenario.recreate()
                node(By.text("Вложения: 3"))
                node(mic).click()
                node(By.desc("Остановить и сохранить")).also {
                    shot("recording-with-3")
                    delay(1350)
                    it.click()
                }
                val saved = withTimeout(30000) {
                    app.dao.observeAll().first { rows -> rows.any { row ->
                        row.attachments.count { it.originalName?.startsWith(marker) == true } == 3
                    } }.single { row -> row.attachments.any { it.originalName?.startsWith(marker) == true } }
                }
                assertEquals(InboxStatus.QUEUED, saved.item.status)
                assertEquals(InboxType.MIXED, saved.item.type)
                assertEquals(4, saved.attachments.size)
                assertTrue(saved.attachments.single { it.mimeType == "audio/mp4" }.sizeBytes > 0)
                assertEquals(3, saved.attachments.count { it.mimeType == "image/png" })
                node(mic)
                shot("saved-once")
            }
        } finally {
            bitmap.recycle()
            files.forEach { context.contentResolver.delete(it, null, null) }
        }
    }

    @Test fun recoveredTranscriptAndOriginalStayVoiceInRoomAndQueue() = runBlocking<Unit> {
        app.settingsRepository.setAutoSync(false)
        val marker = "Номер проверки " + System.currentTimeMillis()
        val id = java.util.UUID.randomUUID().toString()
        val part = java.util.UUID.randomUUID().toString()
        val recording = app.inboxRepository.newVoiceFile()
        val recorder = ru.bruce.dispatcherinbox.util.VoiceRecorder(context)
        // Настоящий M4A с тестового микрофона; сеть и платная модель не требуются.
        instrumentation.runOnMainSync { recorder.start(recording) }
        delay(1200)
        instrumentation.runOnMainSync { recorder.stop() }
        val originalBytes = recording.readBytes()
        assertTrue(originalBytes.isNotEmpty())
        val pending = ru.bruce.dispatcherinbox.capture.CaptureOutbox.pending(context, "manual", id)
        val json = org.json.JSONObject()
            .put("captureId", id).put("handoffRequested", true)
            .put("text", "").put("transcript", marker).put("recordedVoiceId", part)
            .put("attachments", org.json.JSONArray().put(org.json.JSONObject()
                .put("id", part).put("path", recording.absolutePath).put("mime", "audio/mp4")
                .put("name", recording.name).put("size", recording.length())))
        val output = pending.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8)); output.fd.sync()
            pending.finishWrite(output)
        } catch (e: Exception) { pending.failWrite(output); throw e }
        // Точка возобновления после полученной расшифровки, но до фиксации в Room.
        ru.bruce.dispatcherinbox.capture.CaptureSaveWorker.enqueue(context, "manual", id)
        val saved = withTimeout(30000) {
            app.dao.observeAll().first { rows -> rows.any { it.item.id == id } }.single { it.item.id == id }
        }
        assertEquals(InboxType.VOICE, saved.item.type)
        assertEquals(marker, saved.item.text)
        assertArrayEquals(originalBytes, File(saved.attachments.single().localPath).readBytes())
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("destination", "queue")).use {
            val row = node(By.pkg(context.packageName).descContains(marker))
            assertTrue(row.contentDescription.contains("Тип: голосовая запись"))
            assertFalse(row.contentDescription.contains("Тип: текстовая запись"))
            row.click()
            reveal(By.text("Расшифровка голоса"))
            shot("voice-transcript")
        }
    }

    @Test fun textDefaultAndDeletingLastFileKeepMicrophoneAvailable() = runBlocking<Unit> {
        app.settingsRepository.setDefaultOpenMode("text")
        app.settingsRepository.setAutoSync(false)
        val intent = Intent(context, LevelMeterTestActivity::class.java)
        try {
            ActivityScenario.launch<LevelMeterTestActivity>(intent).use { scenario ->
                lateinit var model: ru.bruce.dispatcherinbox.ui.capture.CaptureViewModel
                scenario.onActivity { model = it.model }
                val beforeRows = app.dao.observeAll().first().map { it.item.id }.toSet()
                try {
                    node(By.clazz("android.widget.EditText").focused(true))
                    node(mic)
                    // Hide the keyboard without dispatching a navigation Back event. The text editor remains open.
                    scenario.onActivity { activity -> activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0) }
                    val base = "content://ru.bruce.dispatcherinbox.test.originals/"
                    scenario.onActivity { it.model.addAttachments(listOf(android.net.Uri.parse(base + "one"), android.net.Uri.parse(base + "two"))) }
                    node(By.text("Вложения: 2"))
                    reveal(By.descStartsWith("Убрать вложение 1:")).click()
                    node(By.text("Вложения: 1"))
                    reveal(By.descStartsWith("Убрать вложение 1:")).click()
                    // Do not click a previous layout's node during the asynchronous file removal.
                    assertTrue(device.wait(Until.gone(By.textStartsWith("Вложения:")), 15000))
                    val visibleDone = android.os.SystemClock.elapsedRealtime()
                    val ready = withTimeout(15000) { model.state.first { it.attachments.isEmpty() && !it.isBusy } }
                    assertFalse(ready.isRecording)
                    assertFalse(ready.isError)
                    node(By.desc("Поле текста"))
                    // Immediate genuine user tap after visible completion and an enabled current control.
                    assertTrue(tapFresh(mic, 3000))
                    val clicked = android.os.SystemClock.elapsedRealtime()
                    val active = withTimeout(12000) { model.state.first { it.isRecording || it.isError } }
                    assertTrue("Запись не запустилась: ${active.statusMessage}; elapsed=${clicked-visibleDone}ms", active.isRecording)
                    android.util.Log.i("CatchingComposer", "lastFileRemovalTapMs=${clicked-visibleDone}; recording=${active.isRecording}")
                    node(By.desc("Остановить и сохранить"))
                    assertTrue(tapFresh(By.text("Отменить запись")))
                    withTimeout(12000) { model.state.first { !it.isRecording && !it.isBusy } }
                    node(mic)
                    assertEquals(beforeRows, app.dao.observeAll().first().map { it.item.id }.toSet())
                    // A second real tap starts and stops a fresh recording, producing exactly one queued M4A.
                    assertTrue(tapFresh(mic))
                    node(By.desc("Остановить и сохранить"))
                    delay(1350)
                    assertTrue(tapFresh(By.desc("Остановить и сохранить")))
                    val saved = withTimeout(40000) { app.dao.observeAll().first { rows -> rows.any { it.item.id !in beforeRows } }.single { it.item.id !in beforeRows } }
                    assertEquals(InboxStatus.QUEUED, saved.item.status)
                    assertEquals(InboxType.VOICE, saved.item.type)
                    assertTrue(File(saved.attachments.single().localPath).length() > 0)
                } finally {
                    if (model.state.value.isRecording) instrumentation.runOnMainSync { model.cancelRecording() }
                    withTimeout(15000) { model.state.first { !it.isRecording && !it.isBusy } }
                }
            }
        } finally { app.settingsRepository.setDefaultOpenMode("voice") }
    }
}
