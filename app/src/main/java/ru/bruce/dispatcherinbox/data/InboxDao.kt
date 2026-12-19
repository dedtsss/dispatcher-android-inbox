package ru.bruce.dispatcherinbox.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

// syncedAt фиксируется QueueDrainer только после проверки DriveGateway размера и MD5
// каждой части. Зарезервированные номера сами по себе не доказывают доставку.
// Привязываем подтверждённый итог к тому же аккаунту и полному составу.
internal const val RECEIPT = """
    i.status = 'synced' AND i.syncedAt > 0 AND trim(i.remoteId) <> '' AND EXISTS (
      SELECT 1 FROM drive_checkpoints r WHERE r.remoteId = i.remoteId AND instr(r.`key`, '/') > 1
      AND (i.text IS NOT NULL OR EXISTS (SELECT 1 FROM inbox_attachments a WHERE a.itemId=i.id))
      AND r.`key` = substr(r.`key`, 1, instr(r.`key`, '/')) || CASE
        WHEN (i.text IS NOT NULL) + (SELECT count(*) FROM inbox_attachments a WHERE a.itemId=i.id) > 1
          THEN 'event/' || i.id
        ELSE 'item/' || i.id || '/' || COALESCE((SELECT a.id FROM inbox_attachments a WHERE a.itemId=i.id LIMIT 1), 'text') END
      AND (i.text IS NULL OR EXISTS (SELECT 1 FROM drive_checkpoints t WHERE
        t.`key`=substr(r.`key`, 1, instr(r.`key`, '/')) || 'item/' || i.id || '/text' AND trim(t.remoteId) <> ''))
      AND NOT EXISTS (SELECT 1 FROM inbox_attachments a WHERE a.itemId=i.id AND NOT EXISTS (
        SELECT 1 FROM drive_checkpoints p WHERE p.`key`=substr(r.`key`, 1, instr(r.`key`, '/')) || 'item/' || i.id || '/' || a.id
        AND trim(p.remoteId) <> ''))
    )
"""
internal const val CLEARED_UPDATE = "UPDATE inbox_items SET archivedAt=:at WHERE archivedAt IS NULL AND id IN (SELECT i.id FROM inbox_items i WHERE " + RECEIPT + ")"

@Dao
interface InboxDao {
    @Query("SELECT remoteId FROM drive_checkpoints WHERE `key` = :key")
    suspend fun driveId(key: String): String?

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun putDriveId(checkpoint: ru.bruce.dispatcherinbox.drive.DriveCheckpoint)

    @Insert
    suspend fun insertItem(item: InboxItemEntity)

    @Insert
    suspend fun insertAttachments(attachments: List<InboxAttachmentEntity>)

    @Transaction
    suspend fun insertItemWithAttachments(
        item: InboxItemEntity,
        attachments: List<InboxAttachmentEntity>,
    ) {
        insertItem(item)
        if (attachments.isNotEmpty()) insertAttachments(attachments)
    }

    @Transaction
    @Query("SELECT * FROM inbox_items ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<InboxItemWithAttachments>>

    @Transaction
    @Query("SELECT i.*, CASE WHEN " + RECEIPT + " THEN 1 ELSE 0 END AS confirmed FROM inbox_items i ORDER BY createdAt DESC")
    fun observeDelivery(): Flow<List<DeliveryEntry>>

    @Query(CLEARED_UPDATE + " AND syncedAt <= :cutoff")
    suspend fun hideExpiredReceipts(at: Long, cutoff: Long): Int

    @Query(CLEARED_UPDATE + " AND id IN (:ids)")
    suspend fun hideReceipts(ids: List<String>, at: Long): Int

    @Transaction
    suspend fun hideSelectedReceipts(ids: List<String>, at: Long): Int {
        var count = 0
        for (page in ids.distinct().chunked(300)) count += hideReceipts(page, at)
        return count
    }

    @Transaction
    @Query("SELECT * FROM inbox_items WHERE status IN ('queued', 'error') ORDER BY createdAt ASC")
    suspend fun getPending(): List<InboxItemWithAttachments>

    @Transaction
    @Query("SELECT * FROM inbox_items WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): InboxItemWithAttachments?

    @Query(
        """
        UPDATE inbox_items
        SET status = :status,
            updatedAt = :updatedAt,
            lastError = :lastError,
            remoteId = COALESCE(:remoteId, remoteId),
            retryCount = retryCount + :retryIncrement
        WHERE id = :id
        """,
    )
    suspend fun updateStatus(
        id: String,
        status: String,
        updatedAt: Long,
        lastError: String?,
        remoteId: String? = null,
        retryIncrement: Int = 0,
    )

    @Query("UPDATE inbox_items SET status = 'error', lastError = :message WHERE status = 'syncing'")
    suspend fun recoverInterruptedSyncs(message: String)

    @Query("UPDATE inbox_items SET lastAttemptAt = :at, status = 'syncing', updatedAt = :at, lastError = NULL WHERE id = :id AND status IN ('queued', 'error')")
    suspend fun startAttempt(id: String, at: Long)

    @Query("UPDATE inbox_items SET status = 'synced', updatedAt = :at, syncedAt = :at, remoteId = :remoteId, lastError = NULL WHERE id = :id")
    suspend fun confirmFullUpload(id: String, at: Long, remoteId: String)

    @Transaction
    @Query("SELECT * FROM inbox_items WHERE status = 'synced' AND syncedAt IS NOT NULL AND originalsDeletedAt IS NULL")
    suspend fun getConfirmedForCleanup(): List<InboxItemWithAttachments>

    @Query("UPDATE inbox_items SET originalsDeletedAt = :at WHERE id = :id AND status = 'synced' AND syncedAt IS NOT NULL")
    suspend fun markOriginalsDeleted(id: String, at: Long)

    @Query("DELETE FROM inbox_items WHERE id = :id")
    suspend fun deleteById(id: String)
}
