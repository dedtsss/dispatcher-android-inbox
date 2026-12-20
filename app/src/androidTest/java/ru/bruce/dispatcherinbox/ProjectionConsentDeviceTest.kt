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
        val shotButton = By.pkg(pkg).text("Снимок экрана")
        val preview = By.pkg(pkg).desc("Предпросмотр снимка")
        val spinner = By.res(sys, "screen_share_mode_spinner")
        val primary = By.pkg(sys).res("android", "button1")
        val negative = By.pkg(sys).res("android", "button2")
        try {
            settings.setAutoSync(false)
            settings.setAssistantOpenMode("voice")
            settings.setDefaultOpenMode("voice")
            settings.setAutoStartAssistantRecording(false)
            ActivityScenario.launch(ProjectionFixtureActivity::class.java).use { fixture ->
                node(By.pkg(pkg).desc("Контрольный экран Catching"), "Синтетическое окно")
                fixture.onActivity { it.startActivity(Intent(it, AssistantEntryActivity::class.java).setAction(Intent.ACTION_ASSIST)) }
                node(shotButton, "Кнопка помощника").click()
                node(spinner, "Системный диалог выбора захвата").click()
                // Локаль стандартного AOSP CI en-US; нажимаем доступное действие, а не координату.
                val entireScreen = By.pkg(sys).text("Entire screen")
                node(entireScreen, "Вариант «Entire screen»").click()
                node(By.text("Entire screen").hasAncestor(spinner), "Выбранный режим захвата", 5000)
                phase("system-mode-entire-screen")
                node(primary, "Подтверждение в SystemUI").click()
                phase("system-consent-accepted")
                if (device.wait(Until.findObject(preview), 18000) == null) {
                    // Читаем только штатные сообщения Catching по известным префиксам:
                    // ни снимков постороннего окна, ни дампа содержимого экрана.
                    val labels = listOf("Разрешение не получено", "Этот Android не открыл", "Время запроса истекло",
                        "Система не разрешила снимок", "Съёмка остановлена", "Android остановил съёмку",
                        "Android вернул пустой", "Android не передал снимок", "Не удалось получить снимок",
                        "Android не разрешил снять", "Не удалось штатно завершить съёмку", "Снимок не добавлен", "Снимок добавлен в черновик")
                    val notice = labels.firstNotNullOfOrNull { prefix -> device.findObject(By.pkg(pkg).textStartsWith(prefix))?.text }
                    val count = if (journal.baseFile.exists())
                        runCatching { CaptureOutbox.read(journal).getJSONArray("attachments").length() }.getOrNull() else null
                    phase("preview_missing notice=${notice ?: "none"} attachments=${count ?: "none"}")
                    error("Предпросмотр не появился; сообщение=${notice ?: "нет"}, вложений=${count ?: "нет"}")
                }
                val attached = CaptureOutbox.read(journal).getJSONArray("attachments")
                assertEquals(1, attached.length())
                val entry = attached.getJSONObject(0)
                assertEquals("image/png", entry.getString("mime"))
                val photo = File(entry.getString("path"))
                assertTrue(photo.isFile && photo.length() == entry.getLong("size"))
                val bitmap = checkNotNull(BitmapFactory.decodeFile(photo.path)) { "Кадр не является декодируемым PNG" }
                try { assertFixture(bitmap) } finally { bitmap.recycle() }
                photo.copyTo(File(evidence, "projection-fixture-frame.png"), overwrite = true)
                phase("one-draft-image-with-six-matching-color-markers")
                val beforeDenial = CaptureOutbox.read(journal).toString()
                val bytesBeforeDenial = photo.readBytes()
                assertEquals(rowsBefore, app.dao.observeAll().first().map { it.item.id }.toSet())
                assertEquals(pendingBefore, CaptureOutbox.jobs(context, InboxSource.ASSISTANT).toSet())

                node(shotButton, "Повторный запрос с существующим черновиком").click()
                node(spinner, "Новый диалог: согласие не переиспользовано")
                node(negative, "Отмена в SystemUI").click()
                node(By.pkg(pkg).textContains("Разрешение не получено"), "Понятный отказ")
                node(preview, "После отказа старое вложение осталось")
                assertEquals(beforeDenial, CaptureOutbox.read(journal).toString())
                assertArrayEquals(bytesBeforeDenial, photo.readBytes())
                assertEquals(rowsBefore, app.dao.observeAll().first().map { it.item.id }.toSet())
                assertEquals(pendingBefore, CaptureOutbox.jobs(context, InboxSource.ASSISTANT).toSet())
                phase("system-consent-denied-existing-draft-and-queue-unchanged")
                node(By.pkg(pkg).desc("Убрать вложение"), "Удаление снимка из черновика").click()
                assertTrue(device.wait(Until.gone(preview), 6000))
                assertEquals(0, CaptureOutbox.read(journal).getJSONArray("attachments").length())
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
            settings.setAutoSync(previous.autoSync)
            settings.setAssistantOpenMode(previous.assistantOpenMode)
            settings.setDefaultOpenMode(previous.defaultOpenMode)
            settings.setAutoStartAssistantRecording(previous.autoStartAssistantRecording)
        }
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
