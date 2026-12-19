package ru.bruce.dispatcherinbox.capture

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import ru.bruce.dispatcherinbox.DispatcherApplication
import ru.bruce.dispatcherinbox.data.AttachmentDraft

/** Durable handoff from the assistant panel to the local inbox and its existing Drive queue. */
class CaptureSaveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val source = inputData.getString(KEY_SOURCE) ?: return Result.failure()
        val captureId = inputData.getString(KEY_CAPTURE_ID) ?: return Result.failure()
        if (source !in setOf(ru.bruce.dispatcherinbox.data.InboxSource.ASSISTANT, ru.bruce.dispatcherinbox.data.InboxSource.MANUAL)) return Result.failure()
        val journal = android.util.AtomicFile(java.io.File(applicationContext.filesDir, "capture-$source.json"))
        return try {
            val json = journal.openRead().use { org.json.JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
            if (json.optString("captureId") != captureId) return Result.success()
            val attachments = json.getJSONArray("attachments").let { array -> (0 until array.length()).map { i ->
                array.getJSONObject(i).let { d -> AttachmentDraft(
                    id = d.getString("id"), localPath = d.getString("path"),
                    mimeType = d.optString("mime").takeIf { it.isNotBlank() },
                    originalName = d.optString("name").takeIf { it.isNotBlank() },
                    sizeBytes = d.getLong("size"), checksum = d.optString("checksum").takeIf(String::isNotBlank),
                ) }
            } }
            val rawVoice = json.optString("rawVoicePath").takeIf { it.isNotBlank() && it != "null" }
            val drafts = attachments.toMutableList()
            rawVoice?.let { path ->
                val file = java.io.File(path)
                if (file.exists() && drafts.none { it.localPath == path }) drafts += AttachmentDraft(
                    localPath = path, mimeType = "audio/mp4", originalName = file.name,
                    sizeBytes = file.length(), checksum = null,
                )
            }
            val container = (applicationContext as DispatcherApplication).container
            var text = json.optString("text")
            val voice = drafts.firstOrNull { it.mimeType?.startsWith("audio/") == true }
            if (text.isBlank() && voice != null) {
                try {
                    val settings = container.settingsRepository.settings.first()
                    val (provider, key) = container.settingsRepository.transcriptionCredentials(settings.transcriptionProvider)
                    if (key.isNotBlank()) kotlinx.coroutines.withTimeout(45_000) {
                        ru.bruce.dispatcherinbox.transcription.AudioTranscriber().transcribe(
                            java.io.File(voice.localPath),
                            if (provider == "openai") ru.bruce.dispatcherinbox.transcription.TranscriptionProvider.OPENAI
                                else ru.bruce.dispatcherinbox.transcription.TranscriptionProvider.OPENROUTER,
                            key,
                        )
                    } else ""
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ""
                }.let { transcript ->
                    if (transcript.isNotBlank()) {
                        text = transcript
                        json.put("text", transcript)
                        val output = journal.startWrite()
                        try { output.write(json.toString().toByteArray(Charsets.UTF_8)); journal.finishWrite(output) }
                        catch (error: Exception) { journal.failWrite(output); throw error }
                    }
                }
            }
            container.inboxRepository.save(text, drafts, source, captureId = captureId, scheduleSync = false)
            // Room now owns the originals. Do not wait on WorkManager from its own worker executor.
            runCatching { container.syncScheduler.scheduleAfterCapture() }
            journal.delete()
            java.io.File(applicationContext.filesDir, "capture-save-failed-$captureId").delete()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            runCatching { java.io.File(applicationContext.filesDir, "capture-save-failed-$captureId").writeText(error.javaClass.simpleName) }
            showFailure(captureId)
            Result.failure()
        }
    }

    private fun showFailure(captureId: String) {
        val manager = applicationContext.getSystemService(android.app.NotificationManager::class.java)
        val channel = "capture-save-errors"
        manager.createNotificationChannel(android.app.NotificationChannel(channel, "Сохранение записи", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = android.app.PendingIntent.getActivity(
            applicationContext, captureId.hashCode(),
            android.content.Intent(applicationContext, ru.bruce.dispatcherinbox.assistant.AssistantEntryActivity::class.java)
                .setAction(android.content.Intent.ACTION_ASSIST).putExtra("destination", "capture"),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            manager.notify(captureId.hashCode(), NotificationCompat.Builder(applicationContext, channel)
                .setSmallIcon(ru.bruce.dispatcherinbox.R.drawable.ic_quick_capture_tile)
                .setContentTitle("Catching · запись сохранена в черновике")
                .setContentText("Не удалось передать запись в очередь. Откройте черновик и повторите сохранение")
                .setContentIntent(open).setAutoCancel(true).build())
        }
    }

    companion object {
        const val KEY_SOURCE = "source"
        const val KEY_CAPTURE_ID = "captureId"

        fun enqueue(context: Context, source: String, captureId: String): androidx.work.Operation {
            val request = androidx.work.OneTimeWorkRequestBuilder<CaptureSaveWorker>()
                .setInputData(androidx.work.workDataOf(KEY_SOURCE to source, KEY_CAPTURE_ID to captureId)).build()
            return androidx.work.WorkManager.getInstance(context)
                .enqueueUniqueWork("capture-save-$captureId", androidx.work.ExistingWorkPolicy.KEEP, request)
        }
    }
}
