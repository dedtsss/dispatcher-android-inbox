package ru.bruce.dispatcherinbox.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxItemFactoryTest {
    private val factory = InboxItemFactory(
        now = { 1_700_000_000_000L },
        newId = { "item-1" },
    )

    @Test
    fun `creates queued text item`() {
        val item = factory.create("  Купить молоко  ", emptyList(), InboxSource.MANUAL)

        assertEquals("item-1", item.id)
        assertEquals(InboxType.TEXT, item.type)
        assertEquals("  Купить молоко  ", item.text)
        assertEquals(InboxStatus.QUEUED, item.status)
        assertEquals(1_700_000_000_000L, item.createdAt)
        assertNull(item.lastError)
    }

    @Test
    fun `creates mixed item for text with attachment`() {
        val attachment = AttachmentDraft(
            localPath = "/tmp/photo.jpg",
            mimeType = "image/jpeg",
            originalName = "photo.jpg",
            sizeBytes = 42,
            checksum = "abc",
        )

        val item = factory.create("Посмотри", listOf(attachment), InboxSource.SHARE)

        assertEquals(InboxType.MIXED, item.type)
        assertEquals(InboxSource.SHARE, item.source)
    }

    @Test
    fun `detects voice item from MIME`() {
        val voice = AttachmentDraft(
            localPath = "/tmp/voice.m4a",
            mimeType = "audio/mp4",
            originalName = "voice.m4a",
            sizeBytes = 100,
            checksum = null,
        )

        assertEquals(InboxType.VOICE, factory.create(null, listOf(voice), InboxSource.ASSISTANT).type)
    }

    @Test
    fun `keeps transcription as payload without making a voice entry mixed`() {
        val item = factory.create("  Расшифровка\nзаписи  ", listOf(audio()), InboxSource.ASSISTANT,
            textOrigin = InboxTextOrigin.TRANSCRIPT)

        assertEquals(InboxType.VOICE, item.type)
        assertEquals("  Расшифровка\nзаписи  ", item.text)
        assertEquals(InboxTextOrigin.TRANSCRIPT, item.textOrigin)
        assertFalse(item.hasIndependentText)
    }

    @Test
    fun `identical text entered by author and audio still comprise a mixed entry`() {
        val item = factory.create("Расшифровка", listOf(audio()), InboxSource.MANUAL)

        assertEquals(InboxType.MIXED, item.type)
        assertEquals(InboxTextOrigin.AUTHORED, item.textOrigin)
        assertTrue(item.hasIndependentText)
    }

    @Test
    fun `audio file and separate recording remain mixed without a text component`() {
        val item = factory.create("Расшифровка", listOf(audio(), audio("file.mp3", "audio/mpeg")),
            InboxSource.MANUAL, textOrigin = InboxTextOrigin.TRANSCRIPT)

        assertEquals(InboxType.MIXED, item.type)
        assertEquals(InboxTextOrigin.TRANSCRIPT, item.textOrigin)
        assertFalse(item.hasIndependentText)
    }

    @Test
    fun `older text with unknown origin keeps the previous visible composition`() {
        val item = factory.create("Старый текст", listOf(audio()), InboxSource.ASSISTANT, textOrigin = null)

        assertEquals(InboxType.MIXED, item.type)
        assertEquals("Старый текст", item.text)
        assertNull(item.textOrigin)
        assertTrue(item.hasIndependentText)
    }

    private fun audio(name: String = "voice.m4a", mime: String = "audio/mp4") = AttachmentDraft(
        localPath = "/tmp/$name", mimeType = mime, originalName = name, sizeBytes = 100, checksum = null,
    )
}
