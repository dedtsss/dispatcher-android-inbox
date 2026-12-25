package ru.bruce.dispatcherinbox.ui.settings

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.bruce.dispatcherinbox.drive.DriveConnectActivity
import ru.bruce.dispatcherinbox.sync.SYNC_NOTIFICATION_CHANNEL_ID
import ru.bruce.dispatcherinbox.ui.theme.CaptureAccent
import ru.bruce.dispatcherinbox.update.UpdateSection
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onRequestAssistantRole: () -> Unit,
    onOpenAssistantSettings: () -> Unit,
    onOpenDefaultAppsSettings: () -> Unit,
    onRequestQuickSettingsTile: () -> Unit,
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    val outlinedColors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Параметры Catching", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        UpdateSection()
        HorizontalDivider()
        SettingsHeading("Распознавание голоса")
        Text("После записи выбранный сервис создаёт дословный русский текст. M4A сохраняется отдельно; при ошибке сети или ключа запись остаётся на телефоне.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val selectedProvider = settings.transcriptionProvider
        val selectedKeyExists = if (selectedProvider == "openai") settings.hasOpenAiKey else settings.hasOpenRouterKey
        // Черновик секрета не должен попадать в Bundle при повороте или восстановлении процесса.
        var apiKeyDraft by remember(selectedProvider) { mutableStateOf("") }
        var saveMessage by remember(selectedProvider) { mutableStateOf("") }
        var saveError by remember(selectedProvider) { mutableStateOf(false) }
        var savingKey by remember { mutableStateOf(false) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("openrouter" to "OpenRouter", "openai" to "OpenAI").forEach { (provider, name) ->
                FilterChip(selectedProvider == provider, { viewModel.setTranscriptionProvider(provider) },
                    label = { Text(name) }, enabled = !savingKey, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        OutlinedTextField(
            value = apiKeyDraft,
            onValueChange = { apiKeyDraft = it; saveMessage = ""; saveError = false },
            label = { Text(if (selectedProvider == "openai") "Ключ OpenAI" else "Ключ OpenRouter") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            enabled = !savingKey,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CaptureAccent, focusedLabelColor = CaptureAccent, cursorColor = CaptureAccent,
            ),
            modifier = Modifier.fillMaxWidth(),
            supportingText = { Text(if (selectedKeyExists) "Ключ зашифрован Android Keystore" else "Ключ хранится только на этом устройстве") },
        )
        Button(
            onClick = {
                if (!savingKey) {
                    val value = apiKeyDraft
                    savingKey = true
                    saveError = false
                    saveMessage = ""
                    scope.launch {
                        try {
                            viewModel.setTranscriptionApiKey(selectedProvider, value)
                            apiKeyDraft = ""
                            saveMessage = "Ключ сохранён на устройстве"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            saveError = true
                            saveMessage = "Не удалось сохранить ключ. Повторите попытку."
                        } finally {
                            savingKey = false
                        }
                    }
                }
            },
            enabled = !savingKey && apiKeyDraft.isNotBlank(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(if (savingKey) "Сохраняем ключ…" else "Сохранить ключ на устройстве") }
        if (saveMessage.isNotEmpty()) Text(saveMessage,
            color = if (saveError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider()
        var driveExpanded by rememberSaveable { mutableStateOf(false) }
        var diagnosticsExpanded by rememberSaveable { mutableStateOf(false) }
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button,
                    onClickLabel = if (driveExpanded) "Свернуть Google Drive" else "Подробности Google Drive") { driveExpanded = !driveExpanded }
                    .semantics { stateDescription = if (driveExpanded) "Развёрнуто" else "Свёрнуто" }
                    .padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Google Drive", style = MaterialTheme.typography.titleMedium)
                        Text(if (settings.driveAccount.isBlank()) "Не подключён" else "Аккаунт выбран",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(if (driveExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(24.dp))
                }
                if (driveExpanded) Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(settings.driveAccount.ifBlank { "Аккаунт не выбран" }, style = MaterialTheme.typography.bodyMedium)
                    Text(settings.driveStatus, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Text("Оригиналы → Мой диск / Catching / Inbox. Без сети всё сохраняется на телефоне.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { diagnosticsExpanded = !diagnosticsExpanded }, colors = actionColors,
                        modifier = Modifier.heightIn(min = 48.dp)
                            .semantics { stateDescription = if (diagnosticsExpanded) "Развёрнуто" else "Свёрнуто" }) {
                        Text(if (diagnosticsExpanded) "Скрыть диагностику подключения" else "Диагностика подключения")
                    }
                    if (diagnosticsExpanded) SelectionContainer {
                        Text(settings.driveDiagnostics.ifBlank { "Диагностика появится после попытки подключения" }, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (driveExpanded || settings.driveAccount.isBlank()) TextButton(onClick = {
                    context.startActivity(Intent(context, DriveConnectActivity::class.java))
                }, colors = actionColors, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (settings.driveAccount.isBlank()) "Подключить Google Drive" else "Подключить повторно")
                }
            }
        }
        SettingSwitch("Автосинхронизация", settings.autoSync, viewModel::setAutoSync)
        SettingSwitch("Только по Wi-Fi", settings.wifiOnly, viewModel::setWifiOnly)
        SyncNotificationPermission()
        if (settings.syncLastAttemptAt > 0L) {
            Text("Последняя попытка отправки: ${formatSettingsTime(settings.syncLastAttemptAt)}", style = MaterialTheme.typography.bodySmall)
            Text(settings.syncLastResult.ifBlank { "Попытка началась; подтверждения результата пока нет" },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        var cleanupExpanded by rememberSaveable { mutableStateOf(false) }
        val policies = listOf("keep" to "Не удалять", "after_upload" to "После подтверждённой загрузки", "after_7_days" to "Через 7 дней после загрузки")
        TextButton(onClick = { cleanupExpanded = !cleanupExpanded }, colors = actionColors,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics { stateDescription = if (cleanupExpanded) "Развёрнуто" else "Свёрнуто" }) {
            Text("Локальные копии: ${policies.firstOrNull { it.first == settings.localCopyPolicy }?.second ?: "Не удалять"}")
        }
        if (cleanupExpanded) {
            Text("Очистка только файлов после подтверждённой загрузки полного состава записи в Drive. Метаданные остаются; неотправленные и ошибочные оригиналы сохраняются. Политика применяется только к новым записям, созданным после её включения; старые записи автоматически не очищаются.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.selectableGroup()) {
                policies.forEach { (value, label) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = settings.localCopyPolicy == value,
                        role = Role.RadioButton, onClick = { viewModel.setLocalCopyPolicy(value) }), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = settings.localCopyPolicy == value, onClick = null)
                        Text(label, modifier = Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Text("После локального сохранения панель показывает подтверждение и закрывается. Отправка в Drive выполняется отдельно.", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        SettingsHeading("Открывать по умолчанию")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = settings.defaultOpenMode == "text",
                onClick = { viewModel.setDefaultOpenMode("text") },
                label = { Text("Текст") },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = settings.defaultOpenMode == "voice",
                onClick = { viewModel.setDefaultOpenMode("voice") },
                label = { Text("Голос") },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        HorizontalDivider()
        SettingsHeading("Системный ассистент")
        Text("При вызове ассистента", style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((mode, label) in listOf("text" to "Текст", "voice" to "Голос")) {
                FilterChip(selected = settings.assistantOpenMode == mode, onClick = { viewModel.setAssistantOpenMode(mode) },
                    label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        val voiceMode = settings.assistantOpenMode == "voice"
        SettingSwitch("Сразу начинать запись", voiceMode && settings.autoStartAssistantRecording, viewModel::setAutoStartAssistantRecording,
            enabled = voiceMode)
        if (!voiceMode) Text("Автозапись доступна только в режиме «Голос».",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AssistantStatus()
        Text(
            "На HyperOS экран обычно называется «Помощник и голосовой ввод». Выберите «Catching» как цифрового помощника. Для распознавания записи системный голосовой ввод менять не нужно.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Button(onClick = onRequestAssistantRole, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Запросить роль ассистента")
            }
        }
        OutlinedButton(colors = outlinedColors, onClick = onOpenAssistantSettings, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Открыть выбор ассистента")
        }
        OutlinedButton(colors = outlinedColors, onClick = onOpenDefaultAppsSettings, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Открыть приложения по умолчанию")
        }
        HorizontalDivider()
        SettingsHeading("Быстрый доступ")
        Text(
            "Добавьте плитку «Catching» в шторку. На защищенном экране телефон сначала попросит разблокировку, затем откроет Catching.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Button(onClick = onRequestQuickSettingsTile, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Добавить в шторку")
            }
        } else {
            Text("Откройте шторку → «Изменить» → добавьте плитку «Catching».",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingsHeading(label: String) {
    Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
}

@Composable
private fun SettingSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun AssistantStatus() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var active by remember(context) { mutableStateOf(isAssistantRoleHeld(context)) }

    DisposableEffect(context, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) active = isAssistantRoleHeld(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Surface(
        color = if (active) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            if (active) "Системный статус: Catching активен"
            else "Системный статус: Catching пока не активен",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private fun isAssistantRoleHeld(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        return context.getSystemService(RoleManager::class.java)
            ?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
    }
    val selectedComponent = Settings.Secure.getString(context.contentResolver, "assistant")
        ?.let(android.content.ComponentName::unflattenFromString)
    return selectedComponent?.packageName == context.packageName
}

private fun formatSettingsTime(timestamp: Long): String = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(timestamp))

private enum class NotificationBlock { APP, SYNC_CHANNEL }

private fun notificationBlock(context: Context): NotificationBlock? {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return NotificationBlock.APP
    val channel = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(SYNC_NOTIFICATION_CHANNEL_ID)
    return if (channel?.importance == NotificationManager.IMPORTANCE_NONE) NotificationBlock.SYNC_CHANNEL else null
}

@Composable
private fun SyncNotificationPermission() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var blocked by remember(context) { mutableStateOf(notificationBlock(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { blocked = notificationBlock(context) }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) blocked = notificationBlock(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    blocked?.let { block ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Уведомления о задержке отправки отключены в Android", style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            val colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
            if (block == NotificationBlock.APP && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                TextButton(onClick = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    colors = colors, modifier = Modifier.heightIn(min = 48.dp)) { Text("Разрешить уведомления") }
            }
            TextButton(onClick = {
                val appSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                val details = if (block == NotificationBlock.SYNC_CHANNEL) {
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, SYNC_NOTIFICATION_CHANNEL_ID)
                } else appSettings
                try {
                    context.startActivity(details)
                } catch (_: android.content.ActivityNotFoundException) {
                    try {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.fromParts("package", context.packageName, null)))
                    } catch (_: android.content.ActivityNotFoundException) {
                        android.widget.Toast.makeText(context, "Настройки уведомлений недоступны", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }, colors = colors, modifier = Modifier.heightIn(min = 48.dp)) { Text("Открыть настройки уведомлений Android") }
        }
    }
}
