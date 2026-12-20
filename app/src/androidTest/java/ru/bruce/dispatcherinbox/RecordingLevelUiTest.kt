package ru.bruce.dispatcherinbox

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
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
import ru.bruce.dispatcherinbox.ui.capture.WaveAppearance
import java.io.File

class RecordingLevelUiTest {
    // Пики 80-мс окон PCM офлайн-синтеза Flite/slt. В тесте не используем микрофон как источник этих пиков.
    private val speech = listOf(691, 18781, 17150, 4474, 25827, 23309, 22939, 19654, 20003, 782,
        21560, 25435, 26157, 8147, 157, 23202, 22258, 31494, 8870)

    private fun ribbonImage(device: UiDevice, bounds: Rect, file: File, density: Float): List<Float> {
        assertTrue(device.takeScreenshot(file))
        val bitmap = BitmapFactory.decodeFile(file.path)
        try {
            // Отделяем фиолетовый штрих от фона обеих панелей. Не считаем другой светлый текст.
            return List(WaveAppearance.BAR_COUNT) { index ->
                val x = bounds.left + ((index + 0.5f) * bounds.width() / WaveAppearance.BAR_COUNT).toInt()
                (bounds.top until bounds.bottom).count {
                    val pixel = bitmap.getPixel(x, it)
                    Color.red(pixel) - Color.green(pixel) >= 20 &&
                        Color.blue(pixel) - Color.red(pixel) >= 34 && Color.blue(pixel) >= 110
                } / density
            }
        } finally { bitmap.recycle() }
    }

    private suspend fun awaitSamples(scenario: ActivityScenario<LevelMeterTestActivity>, count: Int): CaptureUiState {
        lateinit var state: CaptureUiState
        withTimeout(10000) {
            var done = false
            while (!done) {
                scenario.onActivity { done = it.measuredPeaks.size >= count; state = it.model.state.value }
                if (!done) delay(20)
            }
        }
        assertTrue(state.isRecording)
        return state
    }

    private suspend fun assertSpeech(scenario: ActivityScenario<LevelMeterTestActivity>, device: UiDevice,
        dir: File, density: Float, bounds: Rect, label: String, journal: StringBuilder) {
        var begin = 0
        scenario.onActivity { begin = it.measuredPeaks.size; it.playPeaks(speech) }
        awaitSamples(scenario, begin + speech.size)
        val heights = ribbonImage(device, bounds, File(dir, "meter-$label-speech.png"), density)
        val painted = heights.filter { it > 1f }
        assertTrue("Речь не оставила различимую огибающую ($label)", painted.size >= 8)
        assertTrue("Голосовая полоса плоская ($label)", painted.max() - painted.min() >= 3f)
        assertTrue("Голосовая полоса упёрлась в край ($label)", painted.max() < bounds.height() / density - 1f)
        journal.append("$label речь: высоты столбцов=$heights, границы=$bounds\n")
    }

    @Test fun controlledPeaksChangeDrawnBarsAndStopRestartClearHistory() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setDefaultOpenMode("voice")
        val device = UiDevice.getInstance(instrumentation)
        val dir = File(context.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
        val journal = StringBuilder("Источник: пики офлайн-синтеза и контрольные значения debug LevelMeterTestActivity. Не проверка физического микрофона.\nCanvas: приложение 30/36dp, помощник 28dp; 48 столбцов, высота не выше 84% области. В тишине нет сигнального штриха.\n")
        val before = container.dao.observeAll().first().map { it.item.id }.toSet()
        ActivityScenario.launch<LevelMeterTestActivity>(Intent(context, LevelMeterTestActivity::class.java)).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись")), 10000))
            lateinit var state: CaptureUiState
            suspend fun phase(raw: Int, label: String, screenshot: Boolean = true): Float {
                var begin = 0
                scenario.onActivity { begin = it.measuredPeaks.size; it.testPeak = raw }
                state = awaitSamples(scenario, begin + 8)
                assertEquals(32, state.recordingLevels.size) // История измерителя не изменена.
                val bounds = device.findObject(By.desc("Уровень микрофона")).visibleBounds
                val density = context.resources.displayMetrics.density
                assertTrue("Индикатор слишком узкий", bounds.width() / density >= 200f)
                assertTrue("Неожиданная высота индикатора", listOf(30f, 36f).any { kotlin.math.abs(bounds.height() / density - it) < 1f })
                var visibleHeight = 0f
                if (screenshot) {
                    val heights = ribbonImage(device, bounds, File(dir, "meter-$label.png"), density)
                    visibleHeight = heights.last()
                    val expected = WaveAppearance.barFraction(state.recordingVisualPeak) * bounds.height() / density
                    assertEquals("Высота столбца не следует измерению $label", expected, visibleHeight, 2.5f)
                    if (label == "silence") assertTrue("Тишина нарисовала ложные пики", heights.all { it == 0f })
                }
                journal.append("$label: raw=$raw; level=${state.recordingAmplitude}; высотаПоследнегоСтолбцаDp=$visibleHeight; boundsPx=$bounds; history=${state.recordingLevels}\n")
                return visibleHeight
            }
            device.findObject(By.desc("Начать запись")).click()
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 5000))
            assertEquals(0f, phase(0, "silence"), 0f)
            val low = phase(256, "low")
            val mid = phase(2048, "mid")
            val loud = phase(16000, "loud")
            assertTrue("Тихий сигнал не виден", low >= 2f)
            assertTrue("Геометрия не различает уровни", mid > low + 2f && loud > mid + 2f)
            assertEquals(0f, phase(0, "pause"), 0f)
            assertSpeech(scenario, device, dir, context.resources.displayMetrics.density,
                device.findObject(By.desc("Уровень микрофона")).visibleBounds, "main", journal)
            device.findObject(By.desc("Остановить и сохранить")).click()
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись").enabled(true)), 10000))
            scenario.onActivity { state = it.model.state.value }
            assertFalse(state.isRecording)
            assertEquals(0f, state.recordingAmplitude, 0f)
            assertTrue(state.recordingLevels.all { it == 0f })
            assertTrue(device.takeScreenshot(File(dir, "meter-stopped.png")))
            val saved = withTimeout(10000) {
                container.dao.observeAll().first { entries -> entries.any { it.item.id !in before } }.single { it.item.id !in before }
            }
            assertTrue(File(saved.attachments.single().localPath).length() > 0)
            assertEquals("queued", saved.item.status)
            // Новый настоящий recorder, но управляемый нулевой пик: старые полоски не возвращаются.
            device.findObject(By.desc("Начать запись")).click()
            assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 5000))
            phase(0, "restart", screenshot = false)
            scenario.onActivity { state = it.model.state.value }
            assertTrue(state.recordingLevels.all { it == 0f })
            delay(600) // Вместе с восемью измерениями запись длится >1 секунды.
            device.findObject(By.desc("Остановить и сохранить")).click()
            assertTrue(device.wait(Until.hasObject(By.desc("Начать запись").enabled(true)), 10000))
            scenario.onActivity { journal.append("Полная последовательность искусственных raw: ${it.measuredPeaks}\n") }
            journal.append("Остановка/повторный старт: history=0, реальный AAC/M4A сохранён локально; это не проверка чувствительности физического микрофона.\n")
        }
        val settings = container.settingsRepository
        val beforeCompact = container.dao.observeAll().first().map { it.item.id }.toSet()
        val previousSettings = settings.settings.first()
        try {
            settings.setAssistantOpenMode("voice")
            settings.setAutoStartAssistantRecording(false)
            val compact = Intent(context, LevelMeterTestActivity::class.java).putExtra(LevelMeterTestActivity.EXTRA_COMPACT, true)
            ActivityScenario.launch<LevelMeterTestActivity>(compact).use { scenario ->
                assertTrue(device.wait(Until.hasObject(By.desc("Начать запись")), 10000))
                device.findObject(By.desc("Начать запись")).click()
                assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 5000))
                awaitSamples(scenario, 8)
                val density = context.resources.displayMetrics.density
                val bounds = device.findObject(By.desc("Уровень микрофона")).visibleBounds
                assertEquals("Площадь полосы помощника", 28f, bounds.height() / density, 0.8f)
                assertTrue("Полоса помощника стала слишком узкой", bounds.width() / density >= 220f)
                assertTrue(ribbonImage(device, bounds, File(dir, "meter-assistant-silence.png"), density).all { it == 0f })
                assertSpeech(scenario, device, dir, density, bounds, "assistant", journal)
                device.findObject(By.text("Отменить запись")).click()
                assertTrue(device.wait(Until.hasObject(By.desc("Начать запись").enabled(true)), 10000))
                scenario.onActivity {
                    assertFalse(it.model.state.value.isRecording)
                    assertTrue(it.model.state.value.recordingLevels.all { value -> value == 0f })
                }
                assertEquals("Отмена проверки помощника не создаёт отправку",
                    beforeCompact, container.dao.observeAll().first().map { it.item.id }.toSet())
            }
        } finally {
            settings.setAssistantOpenMode(previousSettings.assistantOpenMode)
            settings.setAutoStartAssistantRecording(previousSettings.autoStartAssistantRecording)
        }
        File(dir, "meter-measurements.txt").writeText(journal.toString())
    }
}
