package ru.bruce.dispatcherinbox.ui.queue

import ru.bruce.dispatcherinbox.data.inSelectionOrder

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import java.util.Locale
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.bruce.dispatcherinbox.data.InboxItemWithAttachments
import ru.bruce.dispatcherinbox.data.InboxStatus
import ru.bruce.dispatcherinbox.ui.queueTypeCodes
import ru.bruce.dispatcherinbox.ui.queueTypeDescription
import ru.bruce.dispatcherinbox.ui.queueTypeDescriptions
import ru.bruce.dispatcherinbox.ui.voiceOrMixedEntryLabel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun QueueScreen(viewModel: QueueViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val connect = { context.startActivity(android.content.Intent(context, ru.bruce.dispatcherinbox.drive.DriveConnectActivity::class.java)) }
    val entries by viewModel.items.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf(false) }
    var clearIds by androidx.compose.runtime.remember { mutableStateOf<List<String>?>(null) }
    var showUnverified by rememberSaveable { mutableStateOf(false) }
    val sections = entries.groupBy { deliverySection(it.item.status, it.item.archivedAt != null, it.confirmed) }
    val pending = sections[DeliverySection.PENDING].orEmpty()
    val sent = sections[DeliverySection.SENT].orEmpty()
    val unverified = sections[DeliverySection.UNVERIFIED].orEmpty()
    val reviewing = !selected && showUnverified && unverified.isNotEmpty()
    val visible = if (selected) sent else if (reviewing) unverified else pending
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) { viewModel.expireDelivered() }
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("queue-list"),
        state = listState,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "queue-controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Очередь доставки", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(false to "В очереди (${pending.size})", true to "Отправлено (${sent.size})").forEach { (tab, title) ->
                        androidx.compose.material3.FilterChip(
                            selected = selected == tab,
                            onClick = {
                                selected = tab
                                showUnverified = false
                                listState.requestScrollToItem(0)
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            label = { Text(title) },
                        )
                    }
                }
                if (!selected && unverified.isNotEmpty()) TextButton(
                    onClick = { showUnverified = !showUnverified },
                    colors = actionColors, modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(if (reviewing) "Назад к очереди" else "Без подтверждения (${unverified.size})") }
                if (reviewing) Text("У этих старых записей нет полного подтверждения Drive. Автоматически повторно не отправляются.",
                    style = MaterialTheme.typography.bodyMedium)
                if (selected) {
                    Text("Подтверждённые записи видны 7 дней после отправки.", style = MaterialTheme.typography.bodyMedium)
                    if (sent.isNotEmpty()) TextButton(onClick = { clearIds = sent.map { it.item.id } },
                        colors = actionColors, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Очистить отправленные") }
                }
                androidx.compose.material3.HorizontalDivider()
                if (visible.isEmpty()) {
                    Text(if (selected) "Недавних отправок нет" else "Очередь пуста", style = MaterialTheme.typography.titleMedium)
                    Text(if (selected) "Здесь появятся записи, полностью принятые Drive." else "Ожидающие отправки записи появятся здесь.",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        items(visible, key = { "queue-entry-${it.item.id}" }) { row ->
            QueueCard(InboxItemWithAttachments(row.item, row.attachments), settings.driveAccount.isNotBlank(), connect,
                viewModel::retry, viewModel::delete, row.confirmed)
        }
    }

    clearIds?.let { ids -> AlertDialog(
        onDismissRequest = { clearIds = null }, title = { Text("Очистить список отправленных?") },
        text = { Text("Убрать из списка: ${ids.size}. Подтверждения доставки и файлы сохранятся. Очередь и Google Drive не изменятся.") },
        confirmButton = { TextButton(onClick = { clearIds = null; viewModel.clearDelivered(ids) }, colors = actionColors) { Text("Очистить список") } },
        dismissButton = { TextButton(onClick = { clearIds = null }, colors = actionColors) { Text("Отмена") } },
    ) }

}

@Composable
private fun QueueCard(
    entry: InboxItemWithAttachments,
    driveConnected: Boolean,
    onConnect: () -> Unit,
    onRetry: (String) -> Unit,
    onDelete: (String) -> Unit,
    confirmed: Boolean,
) {
    val item = entry.item
    val delivery = ru.bruce.dispatcherinbox.ui.deliveryStatus(item.status, driveConnected)
    val label = if (item.status == InboxStatus.SYNCED && !confirmed) "Нет подтверждения всех частей" else delivery.label
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(item.id) { mutableStateOf(false) }
    val summary = item.text?.takeIf { it.isNotBlank() }
        ?: if (item.type == "voice") "Без расшифровки" else entry.attachments.inSelectionOrder().firstOrNull()?.originalName?.takeIf { it.isNotBlank() }
    val typeDescriptions = queueTypeDescriptions(entry)
    val totalBytes = entry.attachments.sumOf { it.sizeBytes.coerceAtLeast(0) } + (item.text?.toByteArray(Charsets.UTF_8)?.size ?: 0)
    val detailLine = "${formatTime(item.createdAt)} · ${formatSize(totalBytes)}"
    val spokenSummary = summary?.trim()?.let { if (it.length <= 160) it else it.take(160).trimEnd() + "…" }
    Card(
        shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface),
    ) {
        Column {
            Column(
                Modifier.fillMaxWidth().heightIn(min = 80.dp)
                    .testTag("queue-header-${item.id}")
                    .semantics {
                        contentDescription = (typeDescriptions + listOfNotNull(spokenSummary, label, detailLine)).joinToString(". ")
                        stateDescription = if (expanded) "Развёрнуто" else "Свёрнуто"
                    }
                    .clickable(role = Role.Button, onClickLabel = if (expanded) "Свернуть запись" else "Подробности записи") { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        QueueTypeIcons(entry, Modifier.padding(end = 7.dp))
                        Text(listOfNotNull(typeLabel(entry), summary).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null,
                            modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(detailLine,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        val statusIcon = when (item.status) {
                            InboxStatus.SYNCED -> if (confirmed) Icons.Default.Done else Icons.Default.Warning
                            InboxStatus.SYNCING -> Icons.Default.Sync
                            InboxStatus.ERROR -> Icons.Default.Warning
                            else -> Icons.Default.Schedule
                        }
                        val statusColor = when (item.status) {
                            InboxStatus.SYNCED -> if (confirmed) androidx.compose.ui.graphics.Color(0xFF82D8A2) else MaterialTheme.colorScheme.error
                            InboxStatus.ERROR -> MaterialTheme.colorScheme.error
                            InboxStatus.SYNCING -> androidx.compose.ui.graphics.Color(0xFFC2A9F6)
                            else -> androidx.compose.ui.graphics.Color(0xFFF2C56D)
                        }
                        Icon(statusIcon, contentDescription = null, tint = statusColor, modifier = Modifier.size(16.dp))
                        Text(label, style = MaterialTheme.typography.labelMedium, color = statusColor)
                    }
                    item.lastError?.takeIf { item.status == InboxStatus.ERROR }?.let {
                        Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (expanded) Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item.text?.takeIf { it.isNotBlank() }?.let {
                    if (item.textOrigin == ru.bruce.dispatcherinbox.data.InboxTextOrigin.TRANSCRIPT)
                        Text("Расшифровка голоса", style = MaterialTheme.typography.labelLarge)
                    SelectionContainer { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
                Text("Размер оригиналов: ${formatSize(totalBytes)}", style = MaterialTheme.typography.bodySmall)
                entry.attachments.inSelectionOrder().forEachIndexed { index, attachment ->
                    Text("${index + 1}. ${attachment.originalName ?: "Вложение"} · ${formatSize(attachment.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall)
                }
                item.durationMillis?.let { duration ->
                    Text("Длительность: %d:%02d".format(duration / 60000, duration / 1000 % 60), style = MaterialTheme.typography.bodySmall)
                }
                item.lastAttemptAt?.let { Text("Последняя попытка: ${formatTime(it)}", style = MaterialTheme.typography.bodySmall) }
                if (item.retryCount > 0) Text("Неудачных попыток: ${item.retryCount}", style = MaterialTheme.typography.bodySmall)
                item.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                item.syncedAt?.takeIf { confirmed }?.let { Text("Загрузка подтверждена: ${formatTime(it)}", style = MaterialTheme.typography.bodySmall) }
                item.originalsDeletedAt?.let { Text("Локальные копии файлов очищены: ${formatTime(it)}. Метаданные сохранены.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (item.status == InboxStatus.ERROR || item.status == InboxStatus.QUEUED) {
                    OutlinedButton(colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                        onClick = { if (delivery.waitingForDrive) onConnect() else onRetry(item.id) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Text(if (delivery.waitingForDrive) "Подключить Drive" else if (item.status == InboxStatus.ERROR) "Повторить" else "Отправить")
                    }
                }
                if (item.status != InboxStatus.SYNCING) {
                    TextButton(colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        onClick = { confirmDelete = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null)
                        Text("Удалить запись с телефона")
                    }
                }
            }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Удалить запись с телефона?") },
        text = { Text(if (confirmed)
            "Запись и оставшиеся локальные оригиналы будут удалены с телефона. Файлы в Google Drive не удаляются."
            else "Отправка полного состава записи в Drive не подтверждена. Запись и её локальные оригиналы будут удалены без возможности восстановления из Catching.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; if (item.status != InboxStatus.SYNCING) onDelete(item.id) },
            enabled = item.status != InboxStatus.SYNCING,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) { Text("Отмена") } },
    )
}

private fun typeLabel(type: String) = when (type) {
    "text" -> "Текст"
    "voice" -> "Голос"
    "image" -> "Изображение"
    "video" -> "Видео"
    "document" -> "Документ"
    "mixed" -> "Текст и файлы"
    else -> "Файл"
}

private fun typeLabel(entry: InboxItemWithAttachments): String =
    voiceOrMixedEntryLabel(entry) ?: typeLabel(entry.item.type)

@Composable
private fun QueueTypeIcons(entry: InboxItemWithAttachments, modifier: Modifier = Modifier) {
    val types = queueTypeCodes(entry).take(3)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        types.forEach { type ->
            val icon = when (type) {
                "voice" -> Icons.Default.Mic
                "text" -> Icons.Default.TextFields
                "image" -> Icons.Default.Image
                "video" -> Icons.Default.Movie
                "document" -> Icons.Default.Description
                else -> Icons.Default.AttachFile
            }
            val description = queueTypeDescription(type)
            Icon(icon, contentDescription = description, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun formatTime(timestamp: Long): String = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
    .withZone(ZoneId.systemDefault())
    .format(Instant.ofEpochMilli(timestamp))

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "${bytes.coerceAtLeast(0)} Б"
    bytes < 1024 * 1024 -> String.format(Locale.forLanguageTag("ru"), "%.1f КиБ", bytes / 1024.0)
    bytes < 1024 * 1024 * 1024 -> String.format(Locale.forLanguageTag("ru"), "%.1f МиБ", bytes / (1024.0 * 1024))
    else -> String.format(Locale.forLanguageTag("ru"), "%.1f ГиБ", bytes / (1024.0 * 1024 * 1024))
}
