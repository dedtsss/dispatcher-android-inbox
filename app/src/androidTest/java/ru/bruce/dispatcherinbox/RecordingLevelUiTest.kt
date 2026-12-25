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
    // The test fixture uses a real MediaRecorder and a service-owned session; closing the
    // Activity on a failed assertion must not leave the microphone/owner held by that test.
    private suspend fun withRecorderCleanup(
        scenario: ActivityScenario<LevelMeterTestActivity>,
        device: UiDevice,
        dir: File,
        journal: StringBuilder,
        journalName: String,
        failureScreenshot: String,
        block: suspend () -> Unit,
    ) {
        var primaryFailure: Throwable? = null
        try {
            block()
        } catch (error: Throwable) {
            primaryFailure = error
            journal.append("failureType=${error.javaClass.simpleName}\n")
            runCatching { check(device.takeScreenshot(File(dir, failureScreenshot))) }
                .exceptionOrNull()?.let { error.addSuppressed(it) }
            throw error
        } finally {
            // cancelRecording is a no-op on an already stopped fixture. If stop was still
            // saving, wait for that operation rather than opening another recorder.
            val cleanup = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                runCatching {
                    lateinit var model: ru.bruce.dispatcherinbox.ui.capture.CaptureViewModel
                    scenario.onActivity { model = it.model; model.cancelRecording() }
                    val idle = withTimeout(10000) { model.state.first { !it.isRecording && !it.isBusy } }
                    assertFalse("Не удалось завершить тестовую запись", idle.isError)
                    assertEquals(0f, idle.recordingAmplitude, 0f)
                    assertTrue(idle.recordingLevels.all { it == 0f })
                }.exceptionOrNull()
            }
            journal.append("cleanup=${cleanup?.javaClass?.simpleName ?: "idle"}\n")
            if (cleanup != null && primaryFailure == null) {
                runCatching { check(device.takeScreenshot(File(dir, failureScreenshot))) }
                    .exceptionOrNull()?.let { cleanup.addSuppressed(it) }
            }
            val journalError = runCatching { File(dir, journalName).writeText(journal.toString()) }.exceptionOrNull()
            val original = primaryFailure
            if (original != null) {
                listOfNotNull(cleanup, journalError).forEach { original.addSuppressed(it) }
            } else {
                (cleanup ?: journalError)?.let { throw it }
            }
        }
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
            withRecorderCleanup(scenario, device, dir, journal, "meter-measurements.txt", "meter-failure.png") {
                assertTrue(device.wait(Until.hasObject(By.desc("Начать запись")), 10000))
                lateinit var state: CaptureUiState
                suspend fun phase(raw: Int, label: String, screenshot: Boolean = true): Float {
                    var begin = 0
                    var pauseStart = 0L
                    val isPause = label == "pause"
                    scenario.onActivity {
                        begin = it.measuredPeaks.size
                        if (isPause) pauseStart = android.os.SystemClock.elapsedRealtime()
                        it.testPeak = raw
                    }
                    withTimeout(if (isPause) 2000L else 10000L) {
                        var done = false
                        while (!done) {
                            scenario.onActivity { done = it.measuredPeaks.size >= begin + 8; state = it.model.state.value }
                            if (!done) delay(20)
                        }
                    }
                    assertTrue(state.isRecording)
                    assertEquals(32, state.recordingLevels.size)
                    val bounds = device.findObject(By.desc("Уровень микрофона")).visibleBounds
                    val density = context.resources.displayMetrics.density
                    assertTrue("Индикатор слишком узкий", bounds.width() / density >= 200f)
                    assertTrue("Неожиданная высота индикатора", listOf(40f, 64f).any { kotlin.math.abs(bounds.height() / density - it) < 1f })
                    var visibleHeight = 0f
                    if (screenshot) {
                        val image = File(dir, "meter-$label.png")
                        fun measureHeight(): Float {
                            assertTrue(device.takeScreenshot(image))
                            val bitmap = BitmapFactory.decodeFile(image.path)
                            try {
                                // Измеряем последний столбец: светлые пиксели, без полупрозрачной оси.
                                val x = (bounds.right - bounds.width() / 32f / 2).toInt()
                                return (bounds.top until bounds.bottom).count {
                                    val pixel = bitmap.getPixel(x, it)
                                    Color.red(pixel) > 110 && Color.green(pixel) > 110 && Color.blue(pixel) > 110
                                } / density
                            } finally { bitmap.recycle() }
                        }
                        if (isPause) {
                            scenario.onActivity {
                                val zeroSamples = it.measuredPeaks.drop(begin).take(8)
                                assertTrue("Ожидались восемь новых нулевых измерений", zeroSamples.size == 8 && zeroSamples.all { peak -> peak == 0 })
                                state = it.model.state.value
                            }
                        }
                        visibleHeight = measureHeight()
                        if (isPause) {
                            // Model samples and rendered WaveRibbon decay independently; await a
                            // real zero-height frame, not just the eighth zero input sample.
                            val deadline = pauseStart + 2000L
                            journal.append("pause: elapsedMs=${android.os.SystemClock.elapsedRealtime() - pauseStart}; model=${state.recordingAmplitude}; visibleDp=$visibleHeight\n")
                            while ((state.recordingAmplitude != 0f || visibleHeight != 0f) &&
                                android.os.SystemClock.elapsedRealtime() < deadline) {
                                delay(30)
                                scenario.onActivity { state = it.model.state.value }
                                visibleHeight = measureHeight()
                                journal.append("pause: elapsedMs=${android.os.SystemClock.elapsedRealtime() - pauseStart}; model=${state.recordingAmplitude}; visibleDp=$visibleHeight\n")
                            }
                            assertTrue("Полоса не успела затихнуть за 2 секунды", android.os.SystemClock.elapsedRealtime() <= deadline)
                            assertTrue(state.isRecording)
                            assertEquals("Модель не затихла", 0f, state.recordingAmplitude, 0f)
                            assertEquals("Последний столбец не затих", 0f, visibleHeight, 0f)
                        }
                        val expected = if (state.recordingAmplitude == 0f) 0f else maxOf(1f, state.recordingAmplitude * (bounds.height() / density) * 0.92f)
                        assertEquals("Высота столбца не следует измерению $label", expected, visibleHeight, 2.5f)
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
        }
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
        val journal = StringBuilder("Компактный измеритель, только искусственные пики debug fixture.\n")
        ActivityScenario.launch<LevelMeterTestActivity>(intent).use { scenario ->
            withRecorderCleanup(scenario, device, dir, journal, "meter-compact-measurements.txt", "compact-meter-failure.png") {
                lateinit var model: ru.bruce.dispatcherinbox.ui.capture.CaptureViewModel
                scenario.onActivity { model = it.model }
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
                    var begin = 0
                    scenario.onActivity { begin = it.measuredPeaks.size; it.testPeak = raw }
                    withTimeout(10000) {
                        var enough = false
                        while (!enough) {
                            scenario.onActivity { enough = it.measuredPeaks.size >= begin + 12 }
                            if (!enough) delay(20)
                        }
                    }
                    val state = model.state.value
                    assertTrue(state.isRecording)
                    val b = bounds()
                    assertEquals("Голосовой индикатор сместился", idle, b)
                    assertTrue("Кнопка закрытия сместилась", kotlin.math.abs(closeTop - device.findObject(By.desc("Закрыть ассистент")).visibleBounds.top) <= 4)
                    val image = File(dir, "compact-meter-$label.png")
                    assertTrue(device.takeScreenshot(image))
                    val bitmap = BitmapFactory.decodeFile(image.path)
                    val x = (b.right - b.width() / 32f / 2).toInt()
                    val visible = (b.top until b.bottom).count {
                        val pixel = bitmap.getPixel(x, it)
                        Color.red(pixel) > 110 && Color.green(pixel) > 110 && Color.blue(pixel) > 110
                    } / density
                    bitmap.recycle()
                    val expected = if (state.recordingAmplitude == 0f) 0f else maxOf(1f, state.recordingAmplitude * b.height() / density * .92f)
                    journal.append("$label: raw=$raw; model=${state.recordingAmplitude}; visibleDp=$visible; boundsPx=$b\n")
                    assertEquals("Амплитуда на компактной полоске $label", expected, visible, 2.5f)
                    return visible
                }
                device.findObject(By.desc("Начать запись")).click()
                assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 5000))
                assertTrue("Искусственная тишина не дала ноль", phase(0, "silence") <= 1f)
                val low = phase(256, "low")
                val loud = phase(16000, "loud")
                assertTrue("Тихий уровень не виден", low >= 2f)
                assertTrue("Громкий уровень не отличается", loud > low + 4f)
                scenario.onActivity { it.model.cancelRecording(); it.testPeak = 0 }
                val canceled = withTimeout(10000) { model.state.first { !it.isRecording && !it.isBusy } }
                assertEquals(0f, canceled.recordingAmplitude, 0f)
                assertTrue(canceled.recordingLevels.all { it == 0f })
                assertEquals(before, container.dao.observeAll().first().map { it.item.id }.toSet())
                assertTrue(device.wait(Until.hasObject(By.desc("Начать запись").enabled(true)), 10000))
                assertEquals(idle, bounds())
                device.findObject(By.desc("Начать запись")).click()
                assertTrue(device.wait(Until.hasObject(By.desc("Остановить и сохранить")), 5000))
                assertTrue(phase(0, "restart") <= 1f)
                assertTrue(model.state.value.recordingLevels.all { it == 0f })
                phase(2048, "restart-mid")
                device.findObject(By.desc("Остановить и сохранить")).click()
                val saved = withTimeout(10000) {
                    container.dao.observeAll().first { rows -> rows.any { it.item.id !in before } }.single { it.item.id !in before }
                }
                assertEquals("queued", saved.item.status)
                assertTrue(File(saved.attachments.single().localPath).length() > 0)
            }
        }
    }

}
