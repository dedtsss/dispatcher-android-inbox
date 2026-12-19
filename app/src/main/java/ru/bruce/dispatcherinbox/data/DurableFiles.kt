package ru.bruce.dispatcherinbox.data

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException

/** Синхронизация байтов файла не закрепляет запись о нём в родительском каталоге. */
internal object DurableFiles {
    fun ensureDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Не удалось создать каталог оригиналов")
        }
    }

    fun syncDirectory(directory: File) {
        DirectorySyncProbe.beforeSync(directory)
        val fd = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_DIRECTORY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }
}
