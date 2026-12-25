package ru.bruce.dispatcherinbox.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import java.util.UUID

object InboxType {
    const val VOICE = "voice"
    const val TEXT = "text"
    const val IMAGE = "image"
    const val VIDEO = "video"
    const val DOCUMENT = "document"
    const val FILE = "file"
    const val MIXED = "mixed"
}

object InboxTextOrigin {
    const val AUTHORED = "authored"
    const val TRANSCRIPT = "transcript"
}

object InboxStatus {
    const val DRAFT = "draft"
    const val QUEUED = "queued"
    const val SYNCING = "syncing"
    const val SYNCED = "synced"
    const val ERROR = "error"
}

object InboxSource {
    const val MANUAL = "manual"
    const val ASSISTANT = "assistant"
    const val SHARE = "share"
}

@Entity(tableName = "inbox_items")
data class InboxItemEntity(
    @PrimaryKey val id: String,
    val type: String,
    val text: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val status: String,
    val source: String,
    val retryCount: Int,
    val lastError: String?,
    val remoteId: String?,
    val durationMillis: Long? = null,
    val lastAttemptAt: Long? = null,
    val syncedAt: Long? = null,
    val originalsDeletedAt: Long? = null,
    val archivedAt: Long? = null,
    // У старых записей происхождение неизвестно; их состав не переопределяем.
    val textOrigin: String? = null,
)

internal val InboxItemEntity.hasIndependentText: Boolean
    get() = !text.isNullOrBlank() && textOrigin != InboxTextOrigin.TRANSCRIPT

@Entity(
    tableName = "inbox_attachments",
    foreignKeys = [
        ForeignKey(
            entity = InboxItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["itemId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("itemId")],
)
data class InboxAttachmentEntity(
    @PrimaryKey val id: String,
    val itemId: String,
    val localPath: String,
    val mimeType: String?,
    val originalName: String?,
    val sizeBytes: Long,
    val checksum: String?,
    // У старых оригиналов порядок выбора не записывался.
    val selectionIndex: Int? = null,
)

data class InboxItemWithAttachments(
    @Embedded val item: InboxItemEntity,
    @Relation(parentColumn = "id", entityColumn = "itemId")
    val attachments: List<InboxAttachmentEntity>,
)

data class AttachmentDraft(
    val id: String = UUID.randomUUID().toString(),
    val localPath: String,
    val mimeType: String?,
    val originalName: String?,
    val sizeBytes: Long,
    val checksum: String?,
)

data class DeliveryEntry(
    @Embedded val item: InboxItemEntity,
    @Relation(parentColumn = "id", entityColumn = "itemId") val attachments: List<InboxAttachmentEntity>,
    val confirmed: Boolean,
)
