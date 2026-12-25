package ru.bruce.dispatcherinbox.data

import java.util.UUID

class InboxItemFactory(
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    fun create(
        text: String?,
        attachments: List<AttachmentDraft>,
        source: String,
        status: String = InboxStatus.QUEUED,
        textOrigin: String? = InboxTextOrigin.AUTHORED,
    ): InboxItemEntity {
        val normalizedText = text?.takeIf { it.isNotBlank() }
        require(normalizedText != null || attachments.isNotEmpty()) {
            "Нужно добавить текст, голос или файл"
        }
        val origin = textOrigin.takeIf { normalizedText != null }
        if (origin == InboxTextOrigin.TRANSCRIPT) {
            require(attachments.any { it.mimeType.orEmpty().startsWith("audio/", ignoreCase = true) }) {
                "Расшифровка должна иметь аудиооригинал"
            }
        }
        val timestamp = now()
        return InboxItemEntity(
            id = newId(),
            type = determineType(normalizedText.takeUnless { origin == InboxTextOrigin.TRANSCRIPT }, attachments),
            text = normalizedText,
            createdAt = timestamp,
            updatedAt = timestamp,
            status = status,
            source = source,
            retryCount = 0,
            lastError = null,
            remoteId = null,
            textOrigin = origin,
        )
    }

    fun determineType(text: String?, attachments: List<AttachmentDraft>): String {
        if (!text.isNullOrBlank() && attachments.isEmpty()) return InboxType.TEXT
        if (!text.isNullOrBlank() && attachments.isNotEmpty()) return InboxType.MIXED
        if (attachments.size != 1) return InboxType.MIXED

        val mime = attachments.single().mimeType.orEmpty().lowercase()
        return when {
            mime.startsWith("audio/") -> InboxType.VOICE
            mime.startsWith("image/") -> InboxType.IMAGE
            mime.startsWith("video/") -> InboxType.VIDEO
            mime == "application/pdf" || mime.startsWith("text/") -> InboxType.DOCUMENT
            else -> InboxType.FILE
        }
    }
}
