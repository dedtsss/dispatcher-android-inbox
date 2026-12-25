package ru.bruce.dispatcherinbox.capture

import android.content.Context
import android.system.Os
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import ru.bruce.dispatcherinbox.data.DurableFiles
import ru.bruce.dispatcherinbox.data.InboxSource

/** Один редактируемый черновик на экран, но отдельное задание на каждую принятую диктовку. */
internal object CaptureOutbox {
    val changes = MutableStateFlow(0L)
    private val knownFailures = MutableStateFlow(emptySet<String>())
    val sources = listOf(InboxSource.MANUAL, InboxSource.ASSISTANT)
    private fun checked(source: String, id: String) {
        require(source in sources && id.matches(Regex("[A-Za-z0-9-]+")))
    }
    fun draft(context: Context, source: String) = AtomicFile(File(context.filesDir, "capture-$source.json"))
    fun pending(context: Context, source: String, id: String): AtomicFile {
        checked(source, id)
        return AtomicFile(File(context.filesDir, "capture-pending-$source-$id.json"))
    }
    private fun failure(context: Context, id: String) = File(context.filesDir, "capture-save-failed-$id")
    fun read(file: AtomicFile) = file.openRead().use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }

    // Короткое перемещение в том же каталоге: не копирует M4A, не делит журнал со следующим захватом.
    @Synchronized fun seal(context: Context, source: String, id: String) {
        val dst = pending(context, source, id)
        val src = draft(context, source)
        val sealed = read(src)
        check(sealed.getString("captureId") == id && sealed.getBoolean("handoffRequested"))
        check(!dst.baseFile.exists()) { "Задание с таким номером уже существует" }
        Os.rename(src.baseFile.path, dst.baseFile.path)
        DurableFiles.syncDirectory(context.filesDir)
    }
    fun jobs(context: Context, source: String): List<String> {
        val prefix = "capture-pending-$source-"
        return context.filesDir.listFiles().orEmpty().filter {
            it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".json")
        }.sortedBy { it.lastModified() }.map { it.name.removePrefix(prefix).removeSuffix(".json") }
    }
    fun failed(context: Context, source: String): List<String> =
        jobs(context, source).filter { it in knownFailures.value || failure(context, it).isFile }

    fun fail(context: Context, id: String, error: Exception, stage: String = "outbox") {
        val location = error.stackTrace.firstOrNull { it.className.startsWith("ru.bruce.dispatcherinbox.") }
        // Диагностика не содержит текста записей, ключей, имен файлов и путей.
        android.util.Log.w("CatchingCapture",
            "Не удалось сохранить запись: этап=$stage, ошибка=${error.javaClass.simpleName}, " +
                "место=${location?.className}:${location?.lineNumber}")
        noteFailure(id) // Повтор доступен даже при невозможности записать файл ошибки.
        runCatching {
            java.io.FileOutputStream(failure(context, id)).use {
                it.write(error.javaClass.simpleName.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            DurableFiles.syncDirectory(context.filesDir)
        }.onFailure { android.util.Log.w("CatchingCapture", "Не удалось записать признак ошибки сохранения") }
    }

    fun noteFailure(id: String) {
        knownFailures.update { it + id }
        changes.update { it + 1 }
    }

    fun clearFailure(context: Context, id: String) {
        runCatching { failure(context, id).takeIf { it.isFile }?.delete() }
        knownFailures.update { it - id }
        changes.update { it + 1 }
    }
    @Synchronized fun importLegacy(context: Context, source: String) {
        val file = draft(context, source)
        if (!file.baseFile.exists()) return
        val json = read(file)
        if (json.optBoolean("handoffRequested")) seal(context, source, json.getString("captureId"))
    }
}
