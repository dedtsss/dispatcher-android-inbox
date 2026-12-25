package ru.bruce.dispatcherinbox

import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.bruce.dispatcherinbox.capture.CaptureOutbox
import ru.bruce.dispatcherinbox.capture.CaptureSaveWorker
import ru.bruce.dispatcherinbox.data.DirectorySyncProbe
import ru.bruce.dispatcherinbox.data.InboxSource
import ru.bruce.dispatcherinbox.data.InboxTextOrigin
import ru.bruce.dispatcherinbox.data.InboxType
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class CaptureTranscriptionReplayTest {
    @Test
    fun cachedTranscriptAndAudioSurviveFailedCommitWithoutChangingTheirOrigin() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as DispatcherApplication
        val container = context.container
        val autoSync = container.settingsRepository.settings.first().autoSync
        container.settingsRepository.setAutoSync(false)
        try {
            for (extraAudio in listOf(false, true)) {
                val id = UUID.randomUUID().toString()
                val source = InboxSource.MANUAL
                val journal = CaptureOutbox.pending(context, source, id)
                val transcript = "  Расшифровка\nзаписи  "
                val recordedId = UUID.randomUUID().toString()
                val originals = linkedMapOf<String, Pair<File, ByteArray>>()
                if (extraAudio) {
                    originals[UUID.randomUUID().toString()] =
                        container.inboxRepository.newVoiceFile() to byteArrayOf(19, 20, 33)
                }
                originals[recordedId] = container.inboxRepository.newVoiceFile() to byteArrayOf(1, 2, 3, 4)
                val attachments = JSONArray()
                for ((attachmentId, original) in originals) {
                    val (file, bytes) = original
                    file.writeBytes(bytes)
                    container.inboxRepository.makeVoiceDurable(file)
                    val metadata = JSONObject().put("id", attachmentId).put("path", file.absolutePath)
                        .put("mime", if (attachmentId == recordedId) "audio/mp4" else "audio/mpeg")
                        .put("name", file.name).put("size", bytes.size)
                    // Две формы отсутствующего поля в журналах: поле не задано или JSON null.
                    if (extraAudio) metadata.put("checksum", JSONObject.NULL)
                    attachments.put(metadata)
                }
                val savedTranscript = JSONObject().put("captureId", id).put("text", "").put("handoffRequested", true)
                    .put("recordedVoiceId", recordedId).put("transcript", transcript).put("attachments", attachments)
                val stream = journal.startWrite()
                try {
                    stream.write(savedTranscript.toString().toByteArray(Charsets.UTF_8))
                    stream.fd.sync()
                    journal.finishWrite(stream)
                } catch (error: Exception) { journal.failWrite(stream); throw error }
                fun worker() = TestListenableWorkerBuilder<CaptureSaveWorker>(context)
                    .setInputData(workDataOf(CaptureSaveWorker.KEY_SOURCE to source, CaptureSaveWorker.KEY_CAPTURE_ID to id))
                    .build().also { assertSame(context, it.applicationContext) }
                val failureMarker = File(context.filesDir, "capture-save-failed-$id")
                fun failureKind() = failureMarker.takeIf { it.isFile }?.readText() ?: "признак ошибки отсутствует"
                suspend fun assertWorkerResult(expected: ListenableWorker.Result) {
                    val actual = worker().doWork()
                    assertEquals("Ошибка сохранения: ${failureKind()}; дополнительные вложения=$extraAudio", expected, actual)
                }
                val beforeSync = DirectorySyncProbe.beforeSync
                val injected = AtomicBoolean()
                try {
                    DirectorySyncProbe.beforeSync = { directory ->
                        if (directory.name == id && directory.parentFile?.name == "inbox-items") {
                            injected.set(true)
                            throw IOException("Проверка сбоя до фиксации записи")
                        }
                    }
                    assertWorkerResult(ListenableWorker.Result.failure())
                    assertTrue("Исполнитель не дошёл до инъекции сбоя: ${failureKind()}", injected.get())
                    assertEquals("IOException", failureKind())
                    assertNull(container.dao.getById(id))
                    assertEquals("", CaptureOutbox.read(journal).getString("text"))
                    assertEquals(transcript, CaptureOutbox.read(journal).getString("transcript"))
                    originals.values.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }

                    DirectorySyncProbe.beforeSync = beforeSync
                    assertWorkerResult(ListenableWorker.Result.success())
                    val committed = checkNotNull(container.dao.getById(id))
                    assertEquals(if (extraAudio) InboxType.MIXED else InboxType.VOICE, committed.item.type)
                    assertEquals(InboxTextOrigin.TRANSCRIPT, committed.item.textOrigin)
                    assertEquals(transcript, committed.item.text)
                    assertEquals(originals.size, committed.attachments.size)
                    for (attachment in committed.attachments) {
                        assertArrayEquals(originals.getValue(attachment.id).second, File(attachment.localPath).readBytes())
                    }
                    assertFalse(journal.baseFile.exists())
                    assertWorkerResult(ListenableWorker.Result.success())
                    assertEquals(committed, container.dao.getById(id))
                } finally {
                    DirectorySyncProbe.beforeSync = beforeSync
                    journal.delete()
                    CaptureOutbox.clearFailure(context, id)
                    container.inboxRepository.delete(id)
                    originals.values.forEach { (file, _) -> file.delete() }
                }
            }
        } finally {
            container.settingsRepository.setAutoSync(autoSync)
        }
    }
}
