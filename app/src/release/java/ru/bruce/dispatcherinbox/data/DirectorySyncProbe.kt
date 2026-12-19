package ru.bruce.dispatcherinbox.data

import java.io.File

/** Пустой вызов в выпуске, заменить системную синхронизацию нельзя. */
internal object DirectorySyncProbe {
    @Suppress("UNUSED_PARAMETER") fun beforeSync(directory: File) = Unit
}
