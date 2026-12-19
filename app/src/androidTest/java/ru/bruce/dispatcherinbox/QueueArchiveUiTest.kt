package ru.bruce.dispatcherinbox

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
    @Test fun archiveOnlyConfirmedSentEntriesAndRestoreThemFromTheQueue() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        org.junit.Assume.assumeTrue("Сценарий с тестовыми записями запускается только на эмуляторе",
            device.executeShellCommand("getprop ro.kernel.qemu").trim() == "1")
        val context = instrumentation.targetContext
        val container = (context.applicationContext as DispatcherApplication).container
        val previousSettings = container.settingsRepository.settings.first()
        container.settingsRepository.setAutoSync(false)
        container.settingsRepository.setDriveAccount("test@example.invalid")
        val prefix = "queue-archive-${System.nanoTime()}"
        val now = System.currentTimeMillis()
        val existing = container.dao.observeAll().first()
        val existingConfirmed = existing.filter { it.item.archivedAt == null && it.item.status == InboxStatus.SYNCED && it.item.syncedAt != null }
        val existingArchivedIds = existing.filter { it.item.archivedAt != null }.map { it.item.id }.toSet()
        val sentCount = existingConfirmed.size + 1
        val archiveCountAfterCleanup = existingArchivedIds.size + sentCount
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
        entries.forEach { container.dao.insertItem(it) }
        val imageId = "$prefix-image"
        val documentId = "$prefix-document"
        container.dao.insertItemWithAttachments(
            InboxItemEntity(imageId, InboxType.IMAGE, null, now + 10, now + 10, InboxStatus.QUEUED,
                InboxSource.MANUAL, 0, null, null),
            listOf(ru.bruce.dispatcherinbox.data.InboxAttachmentEntity("$imageId-a", imageId, "/synthetic/not-a-file.pdf", "image/png", "not-a-file.pdf", 10, null)),
        )
        container.dao.insertItemWithAttachments(
            InboxItemEntity(documentId, InboxType.DOCUMENT, null, now + 11, now + 11, InboxStatus.QUEUED,
                InboxSource.MANUAL, 0, null, null),
            listOf(ru.bruce.dispatcherinbox.data.InboxAttachmentEntity("$documentId-a", documentId, "/synthetic/not-an-image.jpg", "application/pdf", "not-an-image.jpg", 10, null)),
        )
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                // Заголовок очереди и нижняя вкладка называются одинаково.
                val queueTab = hasText("Очередь") and hasClickAction() and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
                compose.onNode(queueTab).assertIsDisplayed().performClick()
                compose.onNode(queueTab).assertIsSelected()
                compose.onNodeWithText("Последние локальные записи").assertIsDisplayed()

                suspend fun awaitExactCount(label: String, expected: Int, phase: String, timeoutMs: Long) {
                    val text = "$label ($expected)"
                    val action = hasText(text) and hasClickAction()
                    runCatching {
                        compose.waitUntil(timeoutMs) { compose.onAllNodes(action).fetchSemanticsNodes().size == 1 }
                        compose.onNode(action).assertIsDisplayed()
                    }.exceptionOrNull()?.let { failure ->
                        val shown = compose.onAllNodes(hasText(label, substring = true) and hasClickAction())
                            .fetchSemanticsNodes().flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }
                            .joinToString { it.text }
                        val rows = container.dao.observeAll().first()
                        val eligible = rows.count { it.item.archivedAt == null && it.item.status == InboxStatus.SYNCED && it.item.syncedAt != null }
                        val archived = rows.count { it.item.archivedAt != null }
                        val sent = rows.singleOrNull { it.item.id == "$prefix-sent" }?.item
                        throw AssertionError("$phase: ожидалось «$text», показано «$shown»; " +
                            "Room: подтверждено=$eligible, в архиве=$archived, тестовая строка=${sent?.status}, " +
                            "есть подтверждение=${sent?.syncedAt != null}, в архиве=${sent?.archivedAt != null}", failure)
                    }
                }
                val readyToArchive = container.dao.observeAll().first().filter {
                    it.item.archivedAt == null && it.item.status == InboxStatus.SYNCED && it.item.syncedAt != null
                }.map { it.item.id }.toSet()
                val expectedIds = existingConfirmed.map { it.item.id }.toSet() + "$prefix-sent"
                assertTrue("Room: подтверждённые записи до архивации; ожидалось=${expectedIds.size}, получено=${readyToArchive.size}",
                    readyToArchive == expectedIds)
                awaitExactCount("Очистить отправленные", sentCount, "до архивации", 10000)
                suspend fun showExactRow(id: String, archived: Boolean): InboxItemEntity {
                    val rows = container.dao.observeAll().first().filter { (it.item.archivedAt != null) == archived }
                    val index = rows.indexOfFirst { it.item.id == id }
                    assertTrue("Запись не найдена в Room: архив=$archived, строк=${rows.size}", index >= 0)
                    compose.onNodeWithTag("queue-list").performScrollToIndex(index)
                    compose.waitForIdle()
                    return rows[index].item
                }
                suspend fun assertVisibleStatus(id: String, databaseStatus: String, uiStatus: String) {
                    assertEquals(databaseStatus, showExactRow(id, archived = false).status)
                    assertTrue("Статус конкретной строки $id в интерфейсе: ожидается $uiStatus",
                        device.wait(Until.hasObject(By.descContains("$id. $uiStatus")), 3000))
                }
                showExactRow(documentId, archived = false)
                assertTrue(device.wait(Until.hasObject(By.descContains("Тип: документ. not-an-image.jpg")), 3000))
                showExactRow(imageId, archived = false)
                assertTrue(device.wait(Until.hasObject(By.descContains("Тип: фотография. not-a-file.pdf")), 3000))
                assertVisibleStatus("$prefix-failed", InboxStatus.ERROR, "Ошибка загрузки")
                assertVisibleStatus("$prefix-uploading", InboxStatus.SYNCING, "Отправляется")
                assertVisibleStatus("$prefix-waiting", InboxStatus.QUEUED, "На телефоне · В очереди")
                assertVisibleStatus("$prefix-sent", InboxStatus.SYNCED, "Отправлено")
                val evidence = File(context.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
                assertTrue(device.takeScreenshot(File(evidence, "queue-types-and-delivery-status.png")))

                compose.onNode(hasText("Очистить отправленные ($sentCount)") and hasClickAction()).performClick()
                compose.onNodeWithText("Скрыть отправленные из очереди?").assertIsDisplayed()
                compose.onNode(hasText("В архив") and hasClickAction()).performClick()
                awaitExactCount("Архив", archiveCountAfterCleanup, "непосредственно после архивации", 5000)
                val archivedAfterCleanup = container.dao.observeAll().first().filter { it.item.archivedAt != null }.map { it.item.id }.toSet()
                assertTrue("В архив должны попасть ровно Drive-подтверждённые записи",
                    archivedAfterCleanup == existingArchivedIds + expectedIds)
                scenario.recreate()
                awaitExactCount("Архив", archiveCountAfterCleanup, "после пересоздания экрана", 5000)
                compose.onNode(hasText("Архив ($archiveCountAfterCleanup)") and hasClickAction()).performClick()
                compose.onNodeWithText("К очереди").assertIsDisplayed()
                val sent = showExactRow("$prefix-sent", archived = true)
                assertEquals(InboxStatus.SYNCED, sent.status)
                assertNotNull(sent.syncedAt)
                assertNotNull(sent.archivedAt)
                entries.drop(1).forEach {
                    assertNull("Очистка затронула неподтверждённую запись", container.dao.getById(it.id)!!.item.archivedAt)
                }
                // Проверяем действия именно выбранной строки в объединённом дереве Compose.
                val headerAction = hasTestTag("queue-header-${sent.id}") and
                    hasContentDescription("${sent.id}. В архиве · Отправлено", substring = true) and hasClickAction()
                compose.onNode(headerAction).assertExists("Архив: нет действия раскрытия выбранной записи")
                    .performScrollTo().assertIsDisplayed().performClick()
                val restoreAction = hasTestTag("queue-restore-${sent.id}") and
                    hasText("Вернуть в очередь") and hasClickAction()
                compose.onNode(restoreAction).assertExists("Архив: выбранная запись раскрылась без действия возврата")
                    .performScrollTo().assertIsDisplayed().performClick()
                val afterRestore = withTimeout(5000) {
                    container.dao.observeAll().first { rows ->
                        rows.any { it.item.id == "$prefix-sent" && it.item.archivedAt == null }
                    }
                }
                val archivedAfterRestore = afterRestore.filter { it.item.archivedAt != null }.map { it.item.id }.toSet()
                assertTrue("Возврат должен снять архив только с выбранной записи",
                    archivedAfterRestore == archivedAfterCleanup - "$prefix-sent")
                entries.forEach { before ->
                    val after = container.dao.getById(before.id)!!.item
                    assertEquals(before.status, after.status)
                    assertNull("Очистка затронула неподтверждённую запись: ${before.id}", after.archivedAt)
                }
            }
        } finally {
            existingConfirmed.forEach { container.inboxRepository.restoreArchived(it.item.id) }
            container.inboxRepository.restoreArchived(entries.first().id)
            entries.forEach { container.dao.deleteById(it.id) }
            container.dao.deleteById(imageId)
            container.dao.deleteById(documentId)
            container.settingsRepository.setDriveAccount(previousSettings.driveAccount)
            container.settingsRepository.setAutoSync(previousSettings.autoSync)
        }
    }
}
