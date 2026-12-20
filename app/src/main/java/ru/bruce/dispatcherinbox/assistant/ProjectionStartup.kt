package ru.bruce.dispatcherinbox.assistant

import java.nio.ByteBuffer

/** Чёрный кадр при создании Surface не доказывает, что кадра за весь запрос не будет. */
internal class ProjectionStartup {
    var emptyFrames = 0
        private set
    fun acceptsFrame(visible: Boolean): Boolean {
        if (!visible) emptyFrames++
        return visible
    }

    /** Проверяем компоненты RGBA только в пикселях, не в выравнивающих байтах строк. */
    fun hasVisibleRgb(source: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): Boolean {
        require(width > 0 && height > 0 && pixelStride == 4 && rowStride >= width * pixelStride)
        val start = source.position()
        require(start.toLong() + (height - 1L) * rowStride + width * pixelStride <= source.limit())
        for (y in 1..16) for (x in 1..16) {
            val p = start + (height * y / 17) * rowStride + (width * x / 17) * pixelStride
            if (source.get(p + 3) != 0.toByte() &&
                (source.get(p) != 0.toByte() || source.get(p + 1) != 0.toByte() || source.get(p + 2) != 0.toByte())) return true
        }
        return false
    }

    companion object { const val FRAME_TIMEOUT_MS = 3_000L }
}
