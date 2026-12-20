package ru.bruce.dispatcherinbox.ui.capture

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class WaveRibbonPresentationTest {
    @Test fun shorterDenseShapesKeepAQuietAreaAndDifferentiateLevels() {
        assertEquals(48, WaveAppearance.BAR_COUNT)
        assertEquals(28, WaveAppearance.ASSISTANT_HEIGHT_DP)
        assertEquals(30, WaveAppearance.MAIN_SHORT_HEIGHT_DP)
        assertEquals(36, WaveAppearance.MAIN_HEIGHT_DP)
        for (area in listOf(250f, 294f, 335f, 370f)) {
            val slot = area / WaveAppearance.BAR_COUNT
            val gap = slot * (1f - WaveAppearance.BAR_WIDTH_FRACTION)
            assertTrue("The ribbon still looks sparse at $area dp: $gap dp", gap in 0.9f..2.2f)
        }
        val gentle = WaveAppearance.barFraction(0.25f)
        val medium = WaveAppearance.barFraction(0.56f)
        val strong = WaveAppearance.barFraction(0.88f)
        assertTrue(gentle in 0.08f..0.15f)
        assertTrue(medium > gentle * 3)
        assertTrue(strong > medium * 1.8f)
        assertEquals(0.84f, WaveAppearance.barFraction(1f), 0.001f)
        assertEquals(0f, WaveAppearance.barFraction(0.04f), 0f)
        assertEquals(0f, WaveAppearance.barFraction(Float.NaN), 0f)
        assertTrue(WaveAppearance.INK_ALPHA in 0.7f..0.84f)
    }

    @Test fun unevenSpeechPeaksStayDistinctAndTrueSilenceClearsTheRibbon() {
        val ribbon = WaveRibbon()
        val meter = RecordingLevelMeter()
        // Ratios of consonants, vowels and pauses, not a random animation source.
        val syllables = listOf(240, 5600, 11500, 1850, 320, 0, 0, 440, 7800, 2300, 18500, 660, 0, 0, 0)
        var sampleAt = -1L
        var reading = 0f
        var priorEdge = 0f
        var largestChange = 0f
        for (now in 0L..4160L step 16) {
            if (now % 80L == 0L) {
                val index = (now / 80).toInt() - 13
                val raw = syllables.getOrNull(index) ?: 0
                sampleAt = now
                reading = meter.sample(raw).level
            }
            ribbon.frame(now, sampleAt, reading)
            val bars = List(WaveAppearance.BAR_COUNT) { WaveAppearance.barFraction(ribbon.height(it)) }
            val last = bars.last()
            largestChange = maxOf(largestChange, abs(last - priorEdge))
            priorEdge = last
            if (now < 1040L || now == 4160L) {
                assertTrue("Silence gained painted bars at $now", bars.all { it == 0f })
            }
            if (now == 2112L) {
                assertTrue("No syllable peak: ${bars.max()}", bars.max() > 0.49f)
                assertTrue("Only a flat outline", bars.count { it in 0.12f..0.39f } >= 6)
                assertTrue("No gaps between the syllables and silence", bars.count { it == 0f } >= 5)
            }
        }
        assertTrue("UI frame changes are abrupt: $largestChange", largestChange < 0.26f)
    }

    @Test fun denserRibbonDoesNotRepeatAnOlderGroupOfSlotsAtItsRightEdge() {
        val ribbon = WaveRibbon()
        for (now in 0L..1472L step 16) {
            val sampleAt = now - now % 80
            ribbon.frame(now, sampleAt, if (sampleAt in 1040..1200) 0.9f else 0f)
        }
        val bars = List(WaveAppearance.BAR_COUNT) { WaveAppearance.barFraction(ribbon.height(it)) }
        assertTrue("The recent syllable disappeared", bars.drop(33).any { it > 0.2f })
        assertNotEquals("The newest end repeats the beginning", bars.take(15), bars.drop(33))
    }

    @Test fun recentPeakIsNotBackdatedAndAnExpiredReadingDoesNotBecomeAFalseSignal() {
        val ribbon = WaveRibbon()
        ribbon.frame(0, 0, 0f)
        ribbon.frame(29, 29, 1f)
        assertTrue(List(WaveAppearance.BAR_COUNT) { ribbon.height(it) }.all { it == 0f })
        for (now in 40L..420L step 10) ribbon.frame(now, 29, 1f)
        assertTrue(ribbon.height(WaveAppearance.BAR_COUNT - 1) < 0.15f)
        for (now in 430L..2050L step 10) ribbon.frame(now, 29, 1f)
        assertTrue(List(WaveAppearance.BAR_COUNT) { WaveAppearance.barFraction(ribbon.height(it)) }.all { it == 0f })
        // A suspension/restart does not display any of the previous history.
        ribbon.frame(5000, 5000, 0f)
        assertTrue(List(WaveAppearance.BAR_COUNT) { ribbon.height(it) }.all { it == 0f })
    }
}
