package ru.bruce.dispatcherinbox.capture

/** В выпуске нет точки подмены или искусственной задержки. */
internal object CaptureSaveProbe {
    @Suppress("UNUSED_PARAMETER") fun beforeCopy(id: String) = Unit
    @Suppress("UNUSED_PARAMETER") fun beforeScheduling(id: String) = Unit
}
