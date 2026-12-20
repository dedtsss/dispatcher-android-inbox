package ru.bruce.dispatcherinbox.ui.capture

import kotlin.math.pow

/** Общая геометрия полосы. Это огибающая измеренных пиков, не PCM-осциллограмма. */
internal object WaveAppearance {
    const val BAR_COUNT = 48
    const val ASSISTANT_HEIGHT_DP = 28
    const val MAIN_SHORT_HEIGHT_DP = 30
    const val MAIN_HEIGHT_DP = 36
    const val BAR_WIDTH_FRACTION = 0.73f
    const val INK_ALPHA = 0.78f

    fun barFraction(value: Float): Float {
        if (!value.isFinite()) return 0f
        // Сильные слоги выше тихих, но даже полная шкала не занимает всю область.
        // Не дорисовываем минимальный штрих там, где затухание уже неразличимо.
        val fraction = value.coerceIn(0f, 1f).pow(1.65f) * 0.84f
        return if (fraction < 0.026f) 0f else fraction
    }
}
