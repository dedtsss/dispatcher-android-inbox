package ru.bruce.dispatcherinbox

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import ru.bruce.dispatcherinbox.ui.capture.CaptureUiState
import java.io.File

class RecordingLevelUiTest {
    // Проверяется именно пустая голосовая панель, а не восстановленный редактор вложений.
    @get:org.junit.Rule val emptyVoiceSession: org.junit.rules.TestRule = EmulatorDraftFixture()

    private fun capturePixels(destination: File): Boolean {
        // UiAutomation снимает фактический экран без ожидания глобального idle у непрерывного Canvas.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return false
        try {
            val result = destination.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            val privateDir = File(instrumentation.targetContext.filesDir, "catching-ux-evidence").apply { mkdirs() }
            if (result) destination.copyTo(File(privateDir, destination.name), overwrite = true)
            return result
        } finally { image.recycle() }
    }

    // Timestamp the completed screen capture, not PNG encoding or later inspection.
    // Use fixed, previously measured bounds; no accessibility/global-idle lookup on the live Canvas.
    private suspend fun exactZeroFrame(bounds: android.graphics.Rect, started: Long, label: String, allColumns: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val out = File(instrumentation.targetContext.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
        val deadline = started + 2000L
        var lastHeight = -1
        var elapsed = -1L
        while (android.os.SystemClock.elapsedRealtime() <= deadline) {
            val image = instrumentation.uiAutomation.takeScreenshot()
            elapsed = android.os.SystemClock.elapsedRealtime() - started
            if (image != null) try {
                val columns = if (allColumns) 0..31 else 31..31
                lastHeight = columns.sumOf { col ->
                    val x = bounds.left + ((col + .5f) * bounds.width() / 32f).toInt()
                    (bounds.top until bounds.bottom).count { y ->
                        val pixel = image.getPixel(x, y)
                        Color.red(pixel) > 110 && Color.green(pixel) > 110 && Color.blue(pixel) > 110
                    }
                }
                if (lastHeight == 0 && elapsed <= 2000L) {
                    File(out, "meter-$label.png").outputStream().use { assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
                    File(out, "meter-zero-deadlines.txt").appendText("$label: elapsedMs=$elapsed; brightPixels=$lastHeight; allColumns=$allColumns; bounds=$bounds\n")
                    return
                }
            } finally { image.recycle() }
            delay(20)
        }
        File(out, "meter-zero-deadlines.txt").appendText("$label FAIL: elapsedMs=$elapsed; brightPixels=$lastHeight; allColumns=$allColumns\n")
        fail("$label: точный нулевой визуальный кадр за 2с не подтверждён: ${elapsed}ms, ${lastHeight}px")
    }

    private fun freshButtonBounds(device: UiDevice, selector: androidx.test.uiautomator.BySelector): android.graphics.Rect {
        repeat(3) {
            try {
                val button = device.wait(Until.findObject(selector), 5000)
                if (button != null && button.isEnabled) {
                    val b = button.visibleBounds
                    if (b.width() > 0 && b.height() > 0) return b
                }
            } catch (_: androidx.test.uiautomator.StaleObjectException) { }
        }
        error("Свежая активная кнопка не найдена: $selector")
    }

    private fun tapFresh(device: UiDevice, selector: androidx.test.uiautomator.BySelector) {
        val b = freshButtonBounds(device, selector)
        assertTrue(device.click(b.centerX(), b.centerY()))
    }

    private fun checkpoint(label: String) {
        val privateDir = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "catching-ux-evidence").apply { mkdirs() }
        File(privateDir, "meter-checkpoints.txt").appendText(label+"\n")
    }

    private var oldIdle = 0L
    @org.junit.Before fun observeMovingIndicatorWithoutGlobalIdleWait() {
        androidx.test.uiautomator.Configurator.getInstance().let { config ->
            oldIdle = config.waitForIdleTimeout
            config.waitForIdleTimeout = 150L
        }
    }
    @org.junit.After fun restoreAutomationIdle() {
        androidx.test.uiautomator.Configurator.getInstance().waitForIdleTimeout = oldIdle
    }
    private fun releaseTestRecorder(fixture: LevelMeterTestActivity) = AutoCloseable {
        val model=fixture.model
        if(model.state.value.isRecording) android.os.Handler(android.os.Looper.getMainLooper()).post { model.cancelRecording() }
        runBlocking { withTimeout(15000) { model.state.first { !it.isRecording && !it.isBusy } } }
    }

    @Test fun controlledPeaksChangeDrawnBarsAndStopRestartClearHistory() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setDefaultOpenMode("voice")
        val device = UiDevice.getInstance(instrumentation)
        val dir = File(context.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
        val journal = StringBuilder("Источник: управляемые искусственные пики debug LevelMeterTestActivity. Не реальный голос/физическая чувствительность.\nПолноэкранный Canvas: ширина 82% содержимого, высота 40dp на малой высоте / 64dp в обычном режиме; 32 столбца; высота = max(1 dp, level×высотаCanvas×0.92 dp).\n")
        val before = container.dao.observeAll().first().map { it.item.id }.toSet()
        ActivityScenario.launch<LevelMeterTestActivity>(Intent(context, LevelMeterTestActivity::class.java)).use { scenario ->
            lateinit var fixture: LevelMeterTestActivity
            scenario.onActivity { fixture=it }
            releaseTestRecorder(fixture).use {
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись")), 10000))
            lateinit var state: CaptureUiState
            suspend fun phase(raw: Int, label: String, screenshot: Boolean = true): Float {
                checkpoint("start: $label")
                // onActivity() uses a global Android idle barrier. A live 60Hz Canvas need
                // not reach that barrier; observe the thread-safe, actually delivered samples instead.
                val begin=fixture.measuredPeaks.size
                fixture.testPeak=raw
                withTimeout(10000) { while(fixture.measuredPeaks.size < begin+8 || fixture.measuredPeaks.takeLast(8).any { it!=raw }) delay(20) }
                assertTrue(fixture.measuredPeaks.takeLast(8).all { it==raw })
                state=fixture.model.state.value
                checkpoint("model: $label = ${state.recordingAmplitude}")
                assertTrue(state.isRecording)
                assertEquals(32, state.recordingLevels.size)
                val bounds = device.findObject(By.desc("Уровень микрофона")).visibleBounds
                val density = context.resources.displayMetrics.density
                assertTrue("Индикатор слишком узкий", bounds.width() / density >= 200f)
                assertTrue("Неожиданная высота индикатора", listOf(40f, 64f).any { kotlin.math.abs(bounds.height() / density - it) < 1f })
                var visibleHeight = 0f
                if (screenshot) {
                    val image = File(dir, "meter-$label.png")
                    assertTrue(capturePixels(image))
                    val bitmap = BitmapFactory.decodeFile(image.path)
                    // Измеряем последний столбец: светлые пиксели, без полупрозрачной оси.
                    val x = (bounds.right - bounds.width() / 32f / 2).toInt()
                    visibleHeight = (bounds.top until bounds.bottom).count {
                        val pixel = bitmap.getPixel(x, it)
                        Color.red(pixel) > 110 && Color.green(pixel) > 110 && Color.blue(pixel) > 110
                    } / density
                    bitmap.recycle()
                    val expected = if (state.recordingAmplitude == 0f) 0f else maxOf(1f, state.recordingAmplitude * (bounds.height() / density) * 0.92f)
                    assertEquals("Высота столбца не следует измерению $label", expected, visibleHeight, 2.5f)
                }
                journal.append("$label: raw=$raw; level=${state.recordingAmplitude}; высотаПоследнегоСтолбцаDp=$visibleHeight; boundsPx=$bounds; history=${state.recordingLevels}\n")
                checkpoint("geometry: $label = ${visibleHeight}dp")
                return visibleHeight
            }
            tapFresh(device, By.desc("Начать запись").enabled(true))
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 5000))
            assertEquals(0f, phase(0, "silence"), 0f)
            val low = phase(256, "low")
            val mid = phase(2048, "mid")
            val loud = phase(16000, "loud")
            assertTrue("Тихий сигнал не виден", low >= 2f)
            assertTrue("Геометрия не различает уровни", mid > low + 2f && loud > mid + 2f)
            val liveBounds = device.findObject(By.desc("Уровень микрофона")).visibleBounds
            val pauseStart = android.os.SystemClock.elapsedRealtime()
            fixture.testPeak = 0
            exactZeroFrame(liveBounds, pauseStart, "fullscreen-pause-right", false)
            assertEquals(0f, phase(0, "pause"), 0f)
            tapFresh(device, By.desc("Остановить и сохранить").enabled(true))
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись").enabled(true)), 10000))
            state = fixture.model.state.value
            assertFalse(state.isRecording)
            assertEquals(0f, state.recordingAmplitude, 0f)
            assertTrue(state.recordingLevels.all { it == 0f })
            assertTrue(capturePixels(File(dir, "meter-stopped.png")))
            checkpoint("waiting for local event")
            val saved = withTimeout(40000) {
                container.dao.observeAll().first { entries -> entries.any { it.item.id !in before } }.single { it.item.id !in before }
            }
            assertTrue(File(saved.attachments.single().localPath).length() > 0)
            assertEquals("queued", saved.item.status)
            // Новый настоящий recorder, но управляемый нулевой пик: старые полоски не возвращаются.
            tapFresh(device, By.desc("Начать запись").enabled(true))
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 5000))
            phase(0, "restart", screenshot = false)
            state = fixture.model.state.value
            assertTrue(state.recordingLevels.all { it == 0f })
            delay(600) // Вместе с восемью измерениями запись длится >1 секунды.
            tapFresh(device, By.desc("Остановить и сохранить").enabled(true))
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись").enabled(true)), 10000))
            withTimeout(40000) { container.dao.observeAll().first { rows -> rows.count { it.item.id !in before } == 2 } }
            // A third recording exercises the actual full-screen cancellation while visibly loud.
            tapFresh(device, By.desc("Начать запись").enabled(true))
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 5000))
            assertTrue(phase(16000, "cancel-loud") >= 2f)
            val beforeCancel = container.dao.observeAll().first().map { it.item.id }.toSet()
            val cancel = freshButtonBounds(device, By.text("Отменить запись").enabled(true))
            val cancelStart = android.os.SystemClock.elapsedRealtime()
            assertTrue(device.click(cancel.centerX(), cancel.centerY()))
            // Full-screen spacer can move as the cancellation row disappears; measure the actual idle Canvas.
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись").enabled(true)), 2000))
            val cancelBounds = device.findObject(By.desc("Уровень микрофона")).visibleBounds
            exactZeroFrame(cancelBounds, cancelStart, "fullscreen-cancel", true)
            val cleared = withTimeout(10000) { fixture.model.state.first { !it.isRecording && !it.isBusy } }
            assertEquals(0f, cleared.recordingAmplitude, 0f)
            assertTrue(cleared.recordingLevels.all { it == 0f })
            assertEquals(beforeCancel, container.dao.observeAll().first().map { it.item.id }.toSet())
            journal.append("Полная последовательность искусственных raw: ${fixture.measuredPeaks}\n")
            journal.append("Остановка/повторный старт: history=0, реальный AAC/M4A сохранён локально; это не проверка чувствительности физического микрофона.\n")
        }
        }
        File(dir, "meter-measurements.txt").writeText(journal.toString())
    }

    @Test fun compactMeterWithinShortSurfaceRespondsAndResets() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setDefaultOpenMode("voice")
        container.settingsRepository.setAssistantOpenMode("voice")
        container.settingsRepository.setAutoStartAssistantRecording(false)
        val device = UiDevice.getInstance(instrumentation)
        val dir = File(context.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
        val before = container.dao.observeAll().first().map { it.item.id }.toSet()
        val density = context.resources.displayMetrics.density
        val intent = Intent(context, LevelMeterTestActivity::class.java).putExtra("compact", true)
        ActivityScenario.launch<LevelMeterTestActivity>(intent).use { scenario ->
            lateinit var fixture: LevelMeterTestActivity
            scenario.onActivity { fixture=it }
            releaseTestRecorder(fixture).use {
            val model = fixture.model
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись").enabled(true)), 10000))
            fun bounds(): android.graphics.Rect {
                val node = checkNotNull(device.wait(Until.findObject(By.desc("Уровень микрофона")), 5000))
                val b = node.visibleBounds
                assertTrue("Ширина компактного индикатора: $b", b.width() / density in 116f..122f)
                assertTrue("Высота компактного индикатора: $b", b.height() / density in 22f..26f)
                assertTrue("Индикатор за пределами короткой панели: $b", b.top >= 0 && b.bottom <= device.displayHeight)
                return b
            }
            val idle = bounds()
            val closeTop = checkNotNull(device.findObject(By.desc("Закрыть ассистент"))).visibleBounds.top
            suspend fun phase(raw: Int, label: String): Float {
                checkpoint("start: $label")
                val begin=fixture.measuredPeaks.size
                fixture.testPeak=raw
                withTimeout(10000) { while(fixture.measuredPeaks.size < begin+12 || fixture.measuredPeaks.takeLast(12).any { it!=raw }) delay(20) }
                assertTrue(fixture.measuredPeaks.takeLast(12).all { it==raw })
                val state = model.state.value
                checkpoint("model: $label = ${state.recordingAmplitude}")
                assertTrue(state.isRecording)
                val b = bounds()
                assertEquals("Голосовой индикатор сместился", idle, b)
                assertTrue("Кнопка закрытия сместилась", kotlin.math.abs(closeTop - device.findObject(By.desc("Закрыть ассистент")).visibleBounds.top) <= 4)
                val image = File(dir, "compact-meter-$label.png")
                assertTrue(capturePixels(image))
                val bitmap = BitmapFactory.decodeFile(image.path)
                val x = (b.right - b.width() / 32f / 2).toInt()
                val visible = (b.top until b.bottom).count {
                    val pixel = bitmap.getPixel(x, it)
                    Color.red(pixel) > 110 && Color.green(pixel) > 110 && Color.blue(pixel) > 110
                } / density
                bitmap.recycle()
                val expected = if (state.recordingAmplitude == 0f) 0f else maxOf(1f, state.recordingAmplitude * b.height() / density * .92f)
                assertEquals("Амплитуда на компактной полоске $label", expected, visible, 2.5f)
                checkpoint("geometry compact: $label = ${visible}dp")
                return visible
            }
            tapFresh(device, By.desc("Начать запись").enabled(true))
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 5000))
            assertTrue("Искусственная тишина не дала ноль", phase(0, "silence") == 0f)
            val low = phase(256, "low")
            val loud = phase(16000, "loud")
            assertTrue("Тихий уровень не виден", low >= 2f)
            assertTrue("Громкий уровень не отличается", loud > low + 4f)
            val cancelStart = android.os.SystemClock.elapsedRealtime()
            android.os.Handler(android.os.Looper.getMainLooper()).post { fixture.model.cancelRecording(); fixture.testPeak=0 }
            exactZeroFrame(idle, cancelStart, "compact-cancel", true)
            val canceled = withTimeout(10000) { model.state.first { !it.isRecording && !it.isBusy } }
            assertEquals(0f, canceled.recordingAmplitude, 0f)
            assertTrue(canceled.recordingLevels.all { it == 0f })
            assertEquals(before, container.dao.observeAll().first().map { it.item.id }.toSet())
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись").enabled(true)), 10000))
            assertEquals(idle, bounds())
            tapFresh(device, By.desc("Начать запись").enabled(true))
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 5000))
            assertTrue(phase(0, "restart") == 0f)
            assertTrue(model.state.value.recordingLevels.all { it == 0f })
            phase(2048, "restart-mid")
            tapFresh(device, By.desc("Остановить и сохранить").enabled(true))
            checkpoint("waiting for local event")
            val saved = withTimeout(40000) {
                container.dao.observeAll().first { rows -> rows.any { it.item.id !in before } }.single { it.item.id !in before }
            }
            assertEquals("queued", saved.item.status)
            assertTrue(File(saved.attachments.single().localPath).length() > 0)
            }
        }
    }

}
