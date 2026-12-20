package ru.bruce.dispatcherinbox.data

import java.io.File

/** В отладочном APK позволяет проверить отказ именно на закреплении имени в каталоге. */
internal object DirectorySyncProbe {
    @Volatile var beforeSync: (File) -> Unit = {}
}
