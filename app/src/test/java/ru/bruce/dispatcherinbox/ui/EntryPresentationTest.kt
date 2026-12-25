package ru.bruce.dispatcherinbox.ui

import org.junit.Assert.*
import org.junit.Test
import ru.bruce.dispatcherinbox.data.*

class EntryPresentationTest {
    private val audio = attachment("voice", "audio/mp4")
    private val image = attachment("photo", "image/jpeg")
    private val text = "Сохранённый текст"

    @Test
    fun `старое аудио с текстом имеет нейтральную подпись и доступное имя`() {
        val entry = entry()
        val initial = entry.copy()

        assertEquals("Аудио с текстом", voiceOrMixedEntryLabel(entry))
        assertEquals(listOf("Аудио с текстом"), queueTypeDescriptions(entry))
        assertEquals(setOf("text", "voice"), queueTypeCodes(entry))
        assertEquals(initial, entry)
        assertEquals(InboxType.MIXED, entry.item.type)
        assertNull(entry.item.textOrigin)
        assertEquals(text, entry.item.text)
        assertEquals(listOf(audio), entry.attachments)
    }

    @Test
    fun `известный авторский текст с голосом и новая расшифровка различаются`() {
        val authored = entry(origin = InboxTextOrigin.AUTHORED)
        assertEquals("Смешанная запись", voiceOrMixedEntryLabel(authored))
        assertEquals(listOf("Тип: текстовая запись", "Тип: голосовая запись"), queueTypeDescriptions(authored))

        val recognized = entry(origin = InboxTextOrigin.TRANSCRIPT, type = InboxType.VOICE)
        assertEquals("Голос", voiceOrMixedEntryLabel(recognized))
        assertEquals(listOf("Тип: голосовая запись"), queueTypeDescriptions(recognized))
        assertEquals(setOf("voice"), queueTypeCodes(recognized))
        assertEquals(text, recognized.item.text)
    }

    @Test
    fun `нейтральная подпись применяется только к строго одному аудио с неизвестным текстом`() {
        val otherMixed = listOf(
            entry(attachments = listOf(audio, image)),
            entry(attachments = listOf(audio, attachment("second", "audio/mpeg"))),
            entry(attachments = listOf(image)),
            entry(attachments = listOf(attachment("file", null))),
            entry(attachments = emptyList()),
            entry(savedText = " \n"),
            entry(savedText = null),
        )
        otherMixed.forEach {
            assertEquals("Смешанная запись", voiceOrMixedEntryLabel(it))
            assertFalse(queueTypeDescriptions(it).contains("Аудио с текстом"))
        }
        val audioUpperCase = entry(attachments = listOf(attachment("voice", "Audio/MPEG")))
        assertEquals("Аудио с текстом", voiceOrMixedEntryLabel(audioUpperCase))
        assertNull(voiceOrMixedEntryLabel(entry(type = InboxType.IMAGE, attachments = listOf(image), savedText = null)))
    }

    @Test
    fun `дополнительные вложения после распознавания сохраняют смешанный состав без отдельного текста`() {
        val mixed = entry(origin = InboxTextOrigin.TRANSCRIPT, attachments = listOf(audio, image))
        assertEquals("Смешанная запись", voiceOrMixedEntryLabel(mixed))
        assertEquals(setOf("voice", "image"), queueTypeCodes(mixed))
        assertEquals(setOf("Тип: голосовая запись", "Тип: фотография"), queueTypeDescriptions(mixed).toSet())
    }

    private fun entry(
        origin: String? = null,
        type: String = InboxType.MIXED,
        attachments: List<InboxAttachmentEntity> = listOf(audio),
        savedText: String? = text,
    ) = InboxItemWithAttachments(
        InboxItemEntity("event", type, savedText, 123, 123, InboxStatus.QUEUED, InboxSource.MANUAL, 0,
            null, null, textOrigin = origin),
        attachments,
    )

    private fun attachment(id: String, mime: String?) =
        InboxAttachmentEntity(id, "event", "/tmp/$id", mime, id, 100, null)
}
