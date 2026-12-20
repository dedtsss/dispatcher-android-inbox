package ru.bruce.dispatcherinbox.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

class AttachmentStore(private val context: Context) {
    private val stagingDir = File(context.filesDir, "inbox-staging")
    private val itemsDir = File(context.filesDir, "inbox-items")

    suspend fun stage(uri: Uri): AttachmentDraft = withContext(Dispatchers.IO) {
        DurableFiles.ensureDirectory(stagingDir)
        val metadata = readMetadata(context.contentResolver, uri)
        val safeName = sanitizeFileName(metadata.name ?: "attachment")
        val id = UUID.randomUUID().toString()
        val target = File(stagingDir, "$id-$safeName")
        val digest = MessageDigest.getInstance("SHA-256")

        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            } ?: error("Не удалось открыть выбранный файл")
            syncStagingDirectories()
        } catch (error: Exception) {
            target.delete()
            throw error
        }

        AttachmentDraft(
            id = id,
            localPath = target.absolutePath,
            mimeType = context.contentResolver.getType(uri),
            originalName = metadata.name,
            sizeBytes = target.length(),
            checksum = digest.digest().joinToString("") { "%02x".format(it) },
        )
    }

    private fun screenPath(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(stagingDir, "$id-Снимок-экрана.png")
    }
    fun discardUnattachedScreen(id: String) {
        val file = screenPath(id)
        check(!file.exists() || file.delete())
    }
    suspend fun stageScreenshot(id: String, image: android.graphics.Bitmap): AttachmentDraft = withContext(Dispatchers.IO) {
        DurableFiles.ensureDirectory(stagingDir)
        val name = "Снимок-экрана.png"
        val target = screenPath(id)
        try {
            FileOutputStream(target).use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                it.fd.sync()
            }
            syncStagingDirectories()
            AttachmentDraft(id, target.absolutePath, "image/png", name, target.length(), sha256(target))
        } catch (e: Exception) { target.delete(); throw e }
    }

    suspend fun createVoiceDraft(file: File): AttachmentDraft = withContext(Dispatchers.IO) {
        makeVoiceDurable(file)
        AttachmentDraft(
            localPath = file.absolutePath,
            mimeType = "audio/mp4",
            originalName = file.name,
            sizeBytes = file.length(),
            checksum = sha256(file),
        )
    }

    suspend fun commit(itemId: String, draft: AttachmentDraft): InboxAttachmentEntity =
        withContext(Dispatchers.IO) {
            val source = File(draft.localPath)
            require(source.exists()) { "Локальный файл больше недоступен" }
            val targetDir = File(itemsDir, itemId).also(DurableFiles::ensureDirectory)
            val fileName = "${draft.id}-${sanitizeFileName(draft.originalName ?: source.name)}"
            val target = File(targetDir, fileName)
            val digest = MessageDigest.getInstance("SHA-256")
            val checksum = try {
                java.security.DigestInputStream(FileInputStream(source), digest).use { input ->
                    FileOutputStream(target).use { output ->
                        check(input.copyTo(output) == draft.sizeBytes) { "Размер исходного файла изменился" }
                        output.fd.sync()
                    }
                }
                DurableFiles.syncDirectory(targetDir)
                DurableFiles.syncDirectory(itemsDir)
                DurableFiles.syncDirectory(context.filesDir)
                digest.digest().joinToString("") { "%02x".format(it) }.also {
                    check(draft.checksum == null || it == draft.checksum) { "Исходный файл изменился после выбора" }
                }
            } catch (e: Exception) {
                target.delete()
                throw e
            }
            InboxAttachmentEntity(
                id = draft.id,
                itemId = itemId,
                localPath = target.absolutePath,
                mimeType = draft.mimeType,
                originalName = draft.originalName,
                sizeBytes = target.length(),
                checksum = checksum,
            )
        }

    suspend fun deleteDraft(draft: AttachmentDraft) = withContext(Dispatchers.IO) {
        File(draft.localPath).delete()
    }

    suspend fun deleteAttachments(attachments: List<InboxAttachmentEntity>) =
        withContext(Dispatchers.IO) {
            attachments.forEach { File(it.localPath).delete() }
            attachments.map { File(it.localPath).parentFile }.distinct().forEach { directory ->
                directory?.takeIf { it.isDirectory && it.listFiles().isNullOrEmpty() }?.delete()
            }
        }

    suspend fun deleteConfirmedOriginals(entry: InboxItemWithAttachments) = withContext(Dispatchers.IO) {
        val directory = File(itemsDir, entry.item.id).canonicalFile
        val root = itemsDir.canonicalFile
        require(directory.parentFile == root) { "Недопустимый каталог оригиналов" }
        val files = entry.attachments.map { attachment ->
            File(attachment.localPath).canonicalFile.also {
                require(it.parentFile == directory) { "Оригинал вне каталога события; очистка отменена" }
            }
        }
        // При частичном сбое метаданные не отмечаются очищенными. Повтор удалит
        // оставшиеся файлы; удалённые байты уже подтверждены полным успехом Drive.
        files.forEach { require(!it.exists() || it.delete()) { "Не удалось очистить локальную копию" } }
        if (directory.listFiles().isNullOrEmpty()) directory.delete()
    }

    fun newVoiceFile(): File {
        DurableFiles.ensureDirectory(stagingDir)
        return File(stagingDir, "voice-${UUID.randomUUID()}.m4a")
    }

    suspend fun makeVoiceDurable(file: File) = withContext(Dispatchers.IO) {
        require(file.isFile && file.length() > 0) { "Аудиозапись пуста" }
        check(file.parentFile == stagingDir) { "Аудио находится вне каталога записи" }
        FileOutputStream(file, true).use { it.fd.sync() }
        syncStagingDirectories()
    }

    private fun syncStagingDirectories() {
        DurableFiles.syncDirectory(stagingDir)
        DurableFiles.syncDirectory(context.filesDir)
    }

    private fun readMetadata(resolver: ContentResolver, uri: Uri): FileMetadata {
        var name: String? = null
        var size: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIndex >= 0) name = cursor.getString(nameIndex)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
        return FileMetadata(name, size)
    }

    private fun sanitizeFileName(value: String): String =
        value.replace(Regex("[^A-Za-zА-Яа-я0-9._ -]"), "_").take(120).ifBlank { "attachment" }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private data class FileMetadata(val name: String?, val size: Long?)
}
