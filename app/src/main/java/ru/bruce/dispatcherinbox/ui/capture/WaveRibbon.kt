package ru.bruce.dispatcherinbox.ui.capture

import kotlin.math.exp

/** Временная лента только из измеренных пиков; не продолжает тянуть устаревший сигнал. */
internal class WaveRibbon(private val bars: Int = WaveAppearance.BAR_COUNT) {
    private val slots = FloatArray(bars + 1)
    private var last = -1L
    private var sampleAt = -1L
    private var amplitude = 0.0
    private var envelope = 0.0
    private var head = 0
    private var phase = 0L

    fun frame(now: Long, measured: Long, level: Float) {
        if (last < 0 || now < last || now - last > LONG_FRAME_GAP_MS) {
            slots.fill(0f)
            head = 0
            phase = 0
            envelope = 0.0
            sampleAt = -1L
            amplitude = 0.0
            last = now
        }
        var from = last
        if (measured in 0..now && measured > sampleAt) {
            // До метки нового замера ещё действовало предыдущее показание.
            // Разбиваем кадр здесь, а не обнуляем/растягиваем весь старый интервал.
            val switchAt = measured.coerceAtLeast(from)
            advance(from, switchAt)
            sampleAt = measured
            amplitude = if (level.isFinite()) level.coerceIn(0f, 1f).toDouble() else 0.0
            from = switchAt
        }
        advance(from, now)
        last = now
    }

    private fun advance(from: Long, to: Long) {
        var cursor = from
        while (cursor < to) {
            val staleAt = sampleAt + SAMPLE_MAX_AGE_MS
            val fresh = sampleAt >= 0 && cursor < staleAt
            val available = (if (fresh) minOf(staleAt, to) else to) - cursor
            val dt = minOf(available, STEP_MS - phase)
            val target = if (fresh) amplitude else 0.0
            val tau = if (target > envelope) 31.0 else 53.0
            envelope += (target - envelope) * (1 - exp(-dt / tau))
            if (target == 0.0 && envelope < 0.003) envelope = 0.0
            cursor += dt
            phase += dt
            if (phase == STEP_MS) {
                head = (head + 1) % slots.size
                slots[head] = envelope.toFloat()
                phase = 0
            }
        }
    }

    fun height(index: Int): Float {
        val a = (head + index + 1) % slots.size
        val b = (a + 1) % slots.size
        return slots[a] + (slots[b] - slots[a]) * (phase.toFloat() / STEP_MS)
    }

    companion object {
        private const val STEP_MS = 30L // 48 мест, ~1.44 с видимой истории.
        private const val SAMPLE_MAX_AGE_MS = 200L
        private const val LONG_FRAME_GAP_MS = 400L
    }
}
