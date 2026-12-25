package ru.bruce.dispatcherinbox

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import android.content.Intent
import java.io.File
import androidx.test.core.app.ActivityScenario
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import ru.bruce.dispatcherinbox.data.InboxItemEntity
import ru.bruce.dispatcherinbox.data.InboxSource
import ru.bruce.dispatcherinbox.data.InboxStatus
import ru.bruce.dispatcherinbox.data.InboxType

class QueueArchiveUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun clearOnlyReceiptedEntriesAndKeepDeliveryEvidence() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        org.junit.Assume.assumeTrue("Сценарий с тестовыми записями запускается только на эмуляторе",
            device.executeShellCommand("getprop ro.kernel.qemu").trim() == "1")
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, ru.bruce.dispatcherinbox.data.InboxDatabase::class.java).build()
        val dao = db.inboxDao()
        val repo = ru.bruce.dispatcherinbox.data.InboxRepository(dao, container.attachmentStore,
            ru.bruce.dispatcherinbox.data.InboxItemFactory(), container.syncScheduler)
        val connected = container.settingsRepository.settings.first().driveAccount.isNotBlank()
        val prefix = "queue-archive-${System.nanoTime()}"
        val now = System.currentTimeMillis()
        val entries = listOf(
            Triple("sent", InboxStatus.SYNCED, now + 4),
            Triple("waiting", InboxStatus.QUEUED, null),
            Triple("uploading", InboxStatus.SYNCING, null),
            Triple("failed", InboxStatus.ERROR, null),
        ).mapIndexed { index, (label, status, syncedAt) ->
            InboxItemEntity(
                id = "$prefix-$label", type = InboxType.TEXT, text = "$prefix-$label",
                createdAt = now + index, updatedAt = now + index, status = status,
                source = InboxSource.MANUAL, retryCount = 0, lastError = null,
                remoteId = if (syncedAt != null) "confirmed-$prefix" else null, syncedAt = syncedAt,
            )
        }
        entries.forEach { dao.insertItem(it) }
        val imageId = "$prefix-image"
        val documentId = "$prefix-document"
        val legacyAudioId = "$prefix-legacy-audio"
        val legacyAudioText = "Старый текст с аудио"
        dao.insertItemWithAttachments(
            InboxItemEntity(imageId, InboxType.IMAGE, null, now + 10, now + 10, InboxStatus.QUEUED,
                InboxSource.MANUAL, 0, null, null),
            listOf(ru.bruce.dispatcherinbox.data.InboxAttachmentEntity("$imageId-a", imageId, "/synthetic/not-a-file.pdf", "image/png", "not-a-file.pdf", 10, null)),
        )
        dao.insertItemWithAttachments(
            InboxItemEntity(documentId, InboxType.DOCUMENT, null, now + 11, now + 11, InboxStatus.QUEUED,
                InboxSource.MANUAL, 0, null, null),
            listOf(ru.bruce.dispatcherinbox.data.InboxAttachmentEntity("$documentId-a", documentId, "/synthetic/not-an-image.jpg", "application/pdf", "not-an-image.jpg", 10, null)),
        )
        val legacyAudio = InboxItemEntity(legacyAudioId, InboxType.MIXED, legacyAudioText, now + 12, now + 12,
            InboxStatus.QUEUED, InboxSource.ASSISTANT, 0, null, null)
        val legacyOriginal = ru.bruce.dispatcherinbox.data.InboxAttachmentEntity("$legacyAudioId-a", legacyAudioId,
            "/synthetic/old-voice.m4a", "audio/mp4", "old-voice.m4a", 100, null)
        dao.insertItemWithAttachments(legacyAudio, listOf(legacyOriginal))
        dao.putDriveId(ru.bruce.dispatcherinbox.drive.DriveCheckpoint("test@example.invalid/item/$prefix-sent/text", "confirmed-$prefix"))
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                fun showQueue(compact: Boolean = false) { scenario.onActivity { activity ->
                    val model = androidx.lifecycle.ViewModelProvider(activity, ru.bruce.dispatcherinbox.ui.queue.QueueViewModel.Factory(
                        repo, container.settingsRepository))["isolated-queue", ru.bruce.dispatcherinbox.ui.queue.QueueViewModel::class.java]
                    activity.setContent { ru.bruce.dispatcherinbox.ui.theme.DispatcherInboxTheme {
                        if (compact) {
                            val density = Density(LocalDensity.current.density, fontScale = 2f)
                            CompositionLocalProvider(LocalDensity provides density) {
                                Box(Modifier.width(320.dp).height(240.dp)) {
                                    ru.bruce.dispatcherinbox.ui.queue.QueueScreen(model)
                                }
                            }
                        } else ru.bruce.dispatcherinbox.ui.queue.QueueScreen(model)
                    } }
                } }
                showQueue()
                compose.onNodeWithText("Очередь доставки").assertIsDisplayed()
                compose.waitUntil(5000) { device.hasObject(By.text("Отправлено (1)")) }
                fun showRow(id: String) {
                    compose.onNodeWithTag("queue-list").performScrollToKey("queue-entry-$id")
                    compose.onNodeWithTag("queue-header-$id").assertIsDisplayed()
                }
                showRow(legacyAudioId)
                val oldRow = compose.onNodeWithTag("queue-header-$legacyAudioId")
                val oldDescription = oldRow.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
                assertTrue(oldDescription.startsWith("Аудио с текстом. $legacyAudioText."))
                assertFalse(oldDescription.contains("Тип: текстовая запись"))
                assertFalse(oldDescription.contains("Тип: голосовая запись"))
                oldRow.performClick()
                compose.onNodeWithText(legacyAudioText).assertIsDisplayed()
                compose.onNodeWithText("Расшифровка голоса").assertDoesNotExist()
                oldRow.performClick()
                assertEquals(legacyAudio, dao.getById(legacyAudioId)!!.item)
                assertEquals(listOf(legacyOriginal), dao.getById(legacyAudioId)!!.attachments)
                showRow(documentId)
                assertTrue(device.hasObject(By.descContains("Тип: документ. not-an-image.jpg")))
                showRow(imageId)
                assertTrue(device.hasObject(By.descContains("Тип: фотография. not-a-file.pdf")))
                for ((suffix, status) in listOf("waiting" to "На телефоне · В очереди", "uploading" to "Отправляется", "failed" to "Ошибка загрузки")) {
                    showRow("$prefix-$suffix")
                    val expected = if (connected) status else "На телефоне · Ждёт Drive"
                    assertTrue(device.wait(Until.hasObject(By.descContains("$prefix-$suffix. $expected")), 3000))
                }
                compose.onNodeWithTag("queue-list").performScrollToIndex(0)
                compose.onNodeWithText("Отправлено (1)").performClick()
                showRow("$prefix-sent")
                compose.onNodeWithTag("queue-list").performScrollToIndex(0)
                compose.onNodeWithText("Очистить отправленные").performClick()
                compose.onNodeWithText("Очистить список").performClick()
                withTimeout(5000) { dao.observeDelivery().first { rows ->
                    rows.any { it.item.id == "$prefix-sent" && it.confirmed && it.item.archivedAt != null }
                } }
                entries.drop(1).forEach { assertNull(dao.getById(it.id)!!.item.archivedAt) }
                scenario.recreate()
                showQueue(compact = true)
                compose.onNodeWithText("Отправлено (0)").assertIsDisplayed()
                val waitingId = "$prefix-waiting"
                showRow(waitingId)
                compose.onNodeWithTag("queue-header-$waitingId").performClick()
                compose.onNodeWithText("Удалить запись с телефона").performScrollTo().assertIsDisplayed().performClick()
                compose.onNodeWithText("Отмена").assertIsDisplayed().performClick()
                assertNotNull(dao.getById(waitingId))
            }
        } finally {
            db.close()
        }
    }
}
