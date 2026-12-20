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
        val fd = Os.open(directory.path, OsConstants.O_RDONLY, 0)
        try {
            // Проверяем открытый дескриптор, а не изменяемый путь до открытия.
            if (!OsConstants.S_ISDIR(Os.fstat(fd).st_mode)) throw IOException("Ожидался каталог оригиналов")
            Os.fsync(fd)
        } finally {
            Os.close(fd)
        }
    }
}
