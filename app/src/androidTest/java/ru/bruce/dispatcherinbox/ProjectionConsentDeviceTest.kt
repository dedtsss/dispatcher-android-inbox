package ru.bruce.dispatcherinbox

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.bruce.dispatcherinbox.assistant.AssistantEntryActivity
import ru.bruce.dispatcherinbox.capture.CaptureOutbox
import ru.bruce.dispatcherinbox.data.InboxSource
import ru.bruce.dispatcherinbox.ui.capture.ASSISTANT_SCREEN_CAPTURE_ACTION
import java.io.File
import kotlin.math.abs

class ProjectionConsentDeviceTest {
    @Test fun androidConsentCapturesControlPatternOnlyIntoDraftAndDenialLeavesItUnchanged() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        // Никаких автоматических подтверждений на телефоне/обычном стенде.
        assertEquals("только одноразовый стенд", "true", InstrumentationRegistry.getArguments().getString("syntheticProjectionQa"))
        assertEquals("только эмулятор", "1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertEquals("проверяем известный системный диалог AOSP", 35, Build.VERSION.SDK_INT)
        assertEquals("захват допускается только на отключённом от сети эмуляторе", "1",
            device.executeShellCommand("settings get global airplane_mode_on").trim())
        val context = instrumentation.targetContext
        assertPassiveObserver(context.cacheDir)
        val pkg = context.packageName
        val sys = "com.android.systemui"
        val app = (context.applicationContext as DispatcherApplication).container
        val settings = app.settingsRepository
        val previous = settings.settings.first()
        val journal = CaptureOutbox.draft(context, InboxSource.ASSISTANT)
        assertFalse("Стенд не чист: существующий черновик не трогаем", journal.baseFile.exists())
        val pendingBefore = CaptureOutbox.jobs(context, InboxSource.ASSISTANT).toSet()
        val rowsBefore = app.dao.observeAll().first().map { it.item.id }.toSet()
        val evidence = File(context.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
        val trace = File(evidence, "projection-consent-phases.txt")
        trace.writeText("AOSP API 35 · синтетический контрольный экран · без сети\n")
        fun phase(value: String) { trace.appendText("$value\n"); android.util.Log.i("CatchingProjectionQA", value) }
        fun node(selector: BySelector, step: String, timeout: Long = 12000): UiObject2 =
            checkNotNull(device.wait(Until.findObject(selector), timeout)) { "$step · пакет окна: ${device.currentPackageName}" }
        // Compose предоставляет идентификатор без android-приставки «package:id/».
        // Кликабельность нужно проверять отдельно, а не терять узел фильтром.
        val shotButton = By.res(ASSISTANT_SCREEN_CAPTURE_ACTION).pkg(pkg)
        val shotCaption = By.pkg(pkg).text("Снимок экрана")
        val preview = By.pkg(pkg).desc("Предпросмотр снимка")
        val spinner = By.res(sys, "screen_share_mode_spinner")
        val primary = By.pkg(sys).res("android", "button1")
        val negative = By.pkg(sys).res("android", "button2")
        val removeLabel = By.pkg(pkg).descStartsWith("Убрать вложение 1:")
        val removeButton = By.pkg(pkg).descStartsWith("Убрать вложение 1:").clickable(true)
        fun viewport(width: Int, height: Int) {
            device.executeShellCommand("wm size ${width * 2}x${height * 2}")
            val deadline = android.os.SystemClock.elapsedRealtime() + 5000
            while (device.displayWidth != width * 2 && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
            assertEquals("Ширина тестового экрана, px", width * 2, device.displayWidth)
            assertEquals("Высота тестового экрана, px", height * 2, device.displayHeight)
        }
        fun assertPreview(width: Int, height: Int) {
            val thumbnail = device.wait(Until.findObject(preview), 18000)
            if (thumbnail == null) {
                // Читаем только штатные сообщения Catching по известным префиксам:
                // ни снимков постороннего окна, ни дампа содержимого экрана.
                val labels = listOf("Разрешение не получено", "Этот Android не открыл", "Время запроса истекло",
                    "Система не разрешила снимок", "Съёмка остановлена", "Android остановил съёмку",
                    "Android вернул пустой", "Android не передал снимок", "Не удалось получить снимок",
                    "Android не разрешил снять", "Не удалось штатно завершить съёмку", "Снимок не добавлен", "Снимок добавлен в черновик")
                val notice = labels.firstNotNullOfOrNull { prefix -> device.findObject(By.pkg(pkg).textStartsWith(prefix))?.text }
                val count = if (journal.baseFile.exists())
                    runCatching { readPublishedDraft(journal.baseFile).getJSONArray("attachments").length() }.getOrNull() else null
                val close = device.hasObject(By.pkg(pkg).desc("Закрыть ассистент"))
                val shot = device.hasObject(shotButton)
                val remove = device.hasObject(removeButton)
                val save = device.hasObject(By.pkg(pkg).text("Сохранить"))
                phase("preview_missing width=$width notice=${notice ?: "none"} attachments=${count ?: "none"} close=$close shot=$shot remove=$remove save=$save")
                error("Предпросмотр не появился; сообщение=${notice ?: "нет"}, вложений=${count ?: "нет"}")
            }
            val bounds = checkNotNull(thumbnail).visibleBounds
            assertTrue("Превью помещается на $width dp", bounds.left >= 0 && bounds.right <= width * 2 &&
                bounds.top >= 0 && bounds.bottom <= height * 2 && bounds.width() >= 96 && bounds.height() >= 96)
            val remove = device.wait(Until.findObject(removeButton), 6000)
            if (remove == null) {
                // Измерять дочернюю иконку вместо действия нельзя.
                val named = device.findObject(removeLabel)
                phase("remove_not_clickable width=$width node=${named?.className} bounds=${named?.visibleBounds}")
                error("Нет кликабельной кнопки удаления на $width dp")
            }
            val action = remove.visibleBounds
            phase("remove-target dp=${width}x$height bounds=$action clickable=${remove.isClickable} enabled=${remove.isEnabled}")
            assertTrue("Действие удаления на $width dp недоступно", remove.isClickable && remove.isEnabled)
            assertTrue("Действие удаления на $width dp должно помещаться целиком (48×48 dp): $action",
                action.left >= 0 && action.right <= width * 2 && action.top >= 0 && action.bottom <= height * 2 &&
                    action.width() >= 96 && action.height() >= 96)
            // Не подменяем доступность прокруткой: повторное действие должно
            // помещаться сразу рядом с доступным верхним предпросмотром.
            val shot = device.wait(Until.findObject(shotButton), 6000)
            if (shot == null) {
                val scroll = device.findObjects(By.pkg(pkg).scrollable(true)).map { it.visibleBounds }
                phase("repeat_missing dp=${width}x$height preview=$bounds scroll=$scroll label=${device.hasObject(shotCaption)}")
                error("Повторный снимок не виден рядом с предпросмотром на $width dp")
            }
            val shotBounds = shot.visibleBounds
            phase("repeat-target dp=${width}x$height bounds=$shotBounds preview=$bounds clickable=${shot.isClickable} enabled=${shot.isEnabled}")
            assertTrue("Повторный снимок должен быть доступным действием", shot.isClickable && shot.isEnabled)
            assertTrue("Повторный снимок должен целиком помещаться сразу под превью на $width dp: $shotBounds",
                shotBounds.left >= 0 && shotBounds.right <= width * 2 && shotBounds.bottom <= height * 2 &&
                    shotBounds.width() >= 96 && shotBounds.height() >= 96 &&
                    shotBounds.top - bounds.bottom in 0..96)
            phase("preview-visible dp=${width}x$height")
        }
        try {
            settings.setAutoSync(false)
            settings.setAssistantOpenMode("voice")
            settings.setDefaultOpenMode("voice")
            settings.setAutoStartAssistantRecording(false)
            device.executeShellCommand("wm density 320")
            viewport(360, 640)
            ActivityScenario.launch(ProjectionFixtureActivity::class.java).use { fixture ->
                node(By.pkg(pkg).desc("Контрольный экран Catching"), "Синтетическое окно")
                fixture.onActivity { it.startActivity(Intent(it, AssistantEntryActivity::class.java).setAction(Intent.ACTION_ASSIST)) }
                val firstAction = device.wait(Until.findObject(shotButton), 12000)
                if (firstAction == null) {
                    phase("first-action-missing label=${device.hasObject(shotCaption)} panel=${device.hasObject(By.pkg(pkg).desc("Закрыть ассистент"))}")
                    error("Кнопка помощника не найдена по идентификатору Android")
                }
                val firstBounds = firstAction.visibleBounds
                phase("first-action bounds=$firstBounds clickable=${firstAction.isClickable} enabled=${firstAction.isEnabled}")
                assertTrue("Первый снимок должен быть доступным действием", firstAction.isClickable && firstAction.isEnabled)
                assertTrue("Первый снимок должен быть видим целиком (48×48 dp): $firstBounds",
                    firstBounds.left >= 0 && firstBounds.right <= 720 && firstBounds.top >= 0 &&
                        firstBounds.bottom <= 1280 && firstBounds.width() >= 96 && firstBounds.height() >= 96)
                firstAction.click()
                node(spinner, "Системный диалог выбора захвата").click()
                // Локаль стандартного AOSP CI en-US; нажимаем доступное действие, а не координату.
                val entireScreen = By.pkg(sys).text("Entire screen")
                node(entireScreen, "Вариант «Entire screen»").click()
                node(By.text("Entire screen").hasAncestor(spinner), "Выбранный режим захвата", 5000)
                phase("system-mode-entire-screen")
                node(primary, "Подтверждение в SystemUI").click()
                phase("system-consent-accepted")
                // Доказательство получения файла не зависит от того, успела ли
                // открыться панель. В артефакт попадает только проверенный контрольный рисунок.
                val attached = kotlinx.coroutines.withTimeout(18000) {
                    var found: org.json.JSONArray? = null
                    while (found == null) {
                        val value = runCatching { readPublishedDraft(journal.baseFile).getJSONArray("attachments") }.getOrNull()
                        if (value != null && value.length() > 0) found = value else kotlinx.coroutines.delay(60)
                    }
                    checkNotNull(found)
                }
                assertEquals(1, attached.length())
                val entry = attached.getJSONObject(0)
                assertEquals("image/png", entry.getString("mime"))
                val photo = File(entry.getString("path"))
                assertTrue(photo.isFile && photo.length() == entry.getLong("size"))
                val bitmap = checkNotNull(BitmapFactory.decodeFile(photo.path)) { "Кадр не является декодируемым PNG" }
                try { assertFixture(bitmap) } finally { bitmap.recycle() }
                photo.copyTo(File(evidence, "projection-fixture-frame.png"), overwrite = true)
                phase("one-draft-image-with-six-matching-color-markers")
                assertPreview(360, 640)
                val beforeDenial = readPublishedDraft(journal.baseFile).toString()
                val bytesBeforeDenial = photo.readBytes()
                assertEquals(rowsBefore, app.dao.observeAll().first().map { it.item.id }.toSet())
                assertEquals(pendingBefore, CaptureOutbox.jobs(context, InboxSource.ASSISTANT).toSet())

                node(shotButton, "Повторный запрос с существующим черновиком на 360 dp").click()
                phase("repeat-click dp=360x640")
                node(spinner, "Новый диалог: согласие не переиспользовано")
                node(negative, "Отмена в SystemUI").click()
                node(By.pkg(pkg).textContains("Разрешение не получено"), "Понятный отказ")
                assertPreview(360, 640)
                viewport(390, 844)
                assertPreview(390, 844)
                assertEquals(beforeDenial, readPublishedDraft(journal.baseFile).toString())
                assertArrayEquals(bytesBeforeDenial, photo.readBytes())
                assertEquals(rowsBefore, app.dao.observeAll().first().map { it.item.id }.toSet())
                assertEquals(pendingBefore, CaptureOutbox.jobs(context, InboxSource.ASSISTANT).toSet())
                phase("system-consent-denied-existing-draft-and-queue-unchanged")
                node(removeButton, "Удаление снимка из черновика").click()
                assertTrue(device.wait(Until.gone(preview), 6000))
                assertEquals(0, readPublishedDraft(journal.baseFile).getJSONArray("attachments").length())
                val deadline = android.os.SystemClock.elapsedRealtime() + 3000
                while (photo.exists() && android.os.SystemClock.elapsedRealtime() < deadline) kotlinx.coroutines.delay(30)
                assertFalse(photo.exists())
                assertEquals(rowsBefore, app.dao.observeAll().first().map { it.item.id }.toSet())
                node(By.pkg(pkg).desc("Закрыть ассистент"), "Возврат к контрольному окну").click()
                node(By.pkg(pkg).desc("Контрольный экран Catching"), "Вернулся тот же контрольный экран")
            }
            // Черновик был пуст до теста; после проверки в нём нет текста и вложений.
            journal.delete()
            phase("PASS real-android-dialog-and-real-frame; no-save-no-send")
        } finally {
            device.executeShellCommand("wm size reset")
            device.executeShellCommand("wm density reset")
            settings.setAutoSync(previous.autoSync)
            settings.setAssistantOpenMode(previous.assistantOpenMode)
            settings.setDefaultOpenMode(previous.defaultOpenMode)
            settings.setAutoStartAssistantRecording(previous.autoStartAssistantRecording)
        }
    }

    // AtomicFile.openRead — операция восстановления, а не наблюдатель:
    // при открытом обновлении она может удалить .new писателя. Только опубликованный base.
    private fun readPublishedDraft(baseFile: File) = org.json.JSONObject(baseFile.readText(Charsets.UTF_8))

    private fun assertPassiveObserver(cacheDir: File) {
        val base = File.createTempFile("projection-draft-observer-", ".json", cacheDir)
        val writer = android.util.AtomicFile(base)
        try {
            val first = writer.startWrite()
            first.write("""{"attachments":[]}""".toByteArray(Charsets.UTF_8))
            writer.finishWrite(first)

            val next = writer.startWrite()
            try {
                next.write("""{"attachments":[{}]}""".toByteArray(Charsets.UTF_8))
                assertEquals("Пока запись открыта, виден только прежний состав", 0,
                    readPublishedDraft(base).getJSONArray("attachments").length())
                assertTrue("Чтение наблюдателя не должно затрагивать .new", File(base.path + ".new").isFile)
            } finally { writer.finishWrite(next) }
            assertEquals("После завершения записи новый состав опубликован", 1,
                readPublishedDraft(base).getJSONArray("attachments").length())
        } finally { writer.delete() }
    }

    private fun assertFixture(bitmap: Bitmap) {
        assertTrue("Слишком малый кадр", bitmap.width >= 300 && bitmap.height >= 480)
        val colors = listOf(0xFFE84227,0xFF32AB52,0xFF235EED,0xFFF2C20A,0xFFA936E7,0xFF12C4CF)
        colors.forEachIndexed { index, expected ->
            val x = if (index % 2 == 0) 0.24f else 0.76f
            val y = 0.23f + (index / 2) * 0.26f
            val samples = listOf(-0.02f, 0f, 0.02f).flatMap { dx ->
                listOf(-0.015f, 0f, 0.015f).map { dy -> bitmap.getPixel(((x + dx) * bitmap.width).toInt(), ((y + dy) * bitmap.height).toInt()) }
            }
            val match = samples.count { pixel ->
                abs(Color.red(pixel) - Color.red(expected.toInt())) <= 22 &&
                    abs(Color.green(pixel) - Color.green(expected.toInt())) <= 22 &&
                    abs(Color.blue(pixel) - Color.blue(expected.toInt())) <= 22
            }
            assertTrue("Метка ${index + 1} не совпала: $match/9, центр ${samples[4].toUInt().toString(16)}", match >= 8)
        }
    }
}
