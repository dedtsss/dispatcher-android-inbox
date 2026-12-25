package ru.bruce.dispatcherinbox.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ru.bruce.dispatcherinbox.data.AttachmentDraft

class CaptureAudioSelectionTest {
    private val pickedFile = audio("imported", "audio/mpeg")
    private val recording = audio("mic", "audio/mp4")

    @Test
    fun `recorded audio wins over imported audio regardless of attachment order`() {
        assertEquals(recording, selectAudioForRecognition(listOf(pickedFile, recording), recording.id, null))
        assertEquals(recording, selectAudioForRecognition(listOf(recording, pickedFile), recording.id, null))
    }

    @Test
    fun `legacy raw path identifies the recording and ambiguity does not select an arbitrary file`() {
        val drafts = listOf(pickedFile, recording)
        assertEquals(recording, selectAudioForRecognition(drafts, null, recording.localPath))
        assertNull(selectAudioForRecognition(drafts, null, null))
        assertNull(selectAudioForRecognition(drafts, "missing", null))
        assertEquals(recording, selectAudioForRecognition(listOf(recording), null, null))
    }

    private fun audio(id: String, mime: String) = AttachmentDraft(
        id = id, localPath = "/test/$id", mimeType = mime, originalName = id, sizeBytes = 10, checksum = null,
    )
}
