package ru.bruce.dispatcherinbox.capture

/** Барьер копирования исключительно в отладочном APK, без изменения штатного планировщика. */
internal object CaptureSaveProbe {
    @Volatile var beforeCopy: suspend (String) -> Unit = {}
    @Volatile var beforeScheduling: suspend (String) -> Unit = {}
}
