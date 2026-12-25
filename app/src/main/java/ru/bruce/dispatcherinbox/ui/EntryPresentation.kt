package ru.bruce.dispatcherinbox.ui

import ru.bruce.dispatcherinbox.data.InboxItemWithAttachments
import ru.bruce.dispatcherinbox.data.InboxType
import ru.bruce.dispatcherinbox.data.hasIndependentText
import ru.bruce.dispatcherinbox.data.inSelectionOrder

private const val AUDIO_WITH_TEXT = "Аудио с текстом"

// Старый mixed мог означать как ручной текст с аудио, так и расшифровку.
// Меняем только подпись, не присваивая тексту происхождение.
private fun InboxItemWithAttachments.hasAmbiguousAudioText(): Boolean =
    item.type == InboxType.MIXED &&
        item.textOrigin == null &&
        !item.text.isNullOrBlank() &&
        attachments.singleOrNull()?.mimeType?.startsWith("audio/", ignoreCase = true) == true

internal fun voiceOrMixedEntryLabel(entry: InboxItemWithAttachments): String? = when (entry.item.type) {
    InboxType.VOICE -> "Голос"
    InboxType.MIXED -> if (entry.hasAmbiguousAudioText()) AUDIO_WITH_TEXT else "Смешанная запись"
    else -> null
}

internal fun queueTypeCodes(entry: InboxItemWithAttachments): Set<String> = buildSet {
    if (entry.item.hasIndependentText) add("text")
    entry.attachments.inSelectionOrder().forEach { attachment ->
        val mime = attachment.mimeType.orEmpty().lowercase()
        add(when {
            mime.startsWith("audio/") -> "voice"
            mime.startsWith("image/") -> "image"
            mime.startsWith("video/") -> "video"
            mime.isNotBlank() -> "document"
            else -> "file"
        })
    }
    if (isEmpty()) add(entry.item.type)
}

internal fun queueTypeDescription(type: String): String = when (type) {
    "voice" -> "Тип: голосовая запись"
    "text" -> "Тип: текстовая запись"
    "image" -> "Тип: фотография"
    "video" -> "Тип: видео"
    "document" -> "Тип: документ"
    else -> "Тип: файл"
}

internal fun queueTypeDescriptions(entry: InboxItemWithAttachments): List<String> =
    if (entry.hasAmbiguousAudioText()) listOf(AUDIO_WITH_TEXT)
    else queueTypeCodes(entry).take(3).map(::queueTypeDescription)
