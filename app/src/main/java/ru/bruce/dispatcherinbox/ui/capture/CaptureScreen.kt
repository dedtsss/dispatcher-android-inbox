package ru.bruce.dispatcherinbox.ui.capture

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Brush
import ru.bruce.dispatcherinbox.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import ru.bruce.dispatcherinbox.data.AttachmentDraft
import ru.bruce.dispatcherinbox.data.InboxItemWithAttachments
import ru.bruce.dispatcherinbox.data.InboxStatus
import ru.bruce.dispatcherinbox.ui.voiceOrMixedEntryLabel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun CaptureScreen(
    viewModel: CaptureViewModel,
    forceVoiceStart: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onOpenApp: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onScreenshot: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val originalLogo = painterResource(R.drawable.catching_logo)
    val logoTextColor = MaterialTheme.colorScheme.onSurface
    val transparentLogo = remember(originalLogo, logoTextColor) { CatchingLogoPainter(originalLogo, logoTextColor) }
    val cat = remember(originalLogo) { CatchingCatPainter(originalLogo) }
    val context = LocalContext.current
    var textExpanded by rememberSaveable { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var requestedAutoStart by rememberSaveable { mutableStateOf(false) }

    val audioPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) viewModel.startRecording() else viewModel.onAudioPermissionDenied()
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        viewModel.addAttachments(uris)
    }
    fun startWithPermission() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            viewModel.startRecording()
        } else {
            audioPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(state.defaultOpenMode, state.assistantOpenMode, forceVoiceStart) {
        if (!requestedAutoStart && state.defaultOpenMode != null && state.assistantOpenMode != null) {
            requestedAutoStart = true
            val mode = CaptureEntryPolicy.mode(compact, state.defaultOpenMode!!, state.assistantOpenMode!!, forceVoiceStart)
            textExpanded = mode == "text" && !state.isRecording && state.attachments.isEmpty()
            if (state.failedSaves.isEmpty() && CaptureEntryPolicy.autoRecord(compact, mode, state.autoStartAssistantRecording, forceVoiceStart)) startWithPermission()
        }
    }
    LaunchedEffect(textExpanded) {
        if (textExpanded) {
            // Ждём появления поля и завершения перемещения нижней карточки.
            kotlinx.coroutines.delay(180)
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val confirmed = state.handedOff || state.localCommitted
    LaunchedEffect(confirmed) {
        if (confirmed) { textExpanded = false; keyboard?.hide() }
    }
    LaunchedEffect(compact, lifecycleOwner, confirmed) {
        if (compact && confirmed) lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            // Сохраняем видимый индикатор после отрисовки, а не только с момента
            // обновления ViewModel: accessibility/UI может увидеть его позже.
            kotlinx.coroutines.delay(1_500)
            onClose()
        }
    }

    val editing = textExpanded || state.text.isNotEmpty() || state.attachments.isNotEmpty()
    val editorFooter = editing && !(compact && confirmed)
    val recordingAction = {
        if (state.isRecording) viewModel.stopRecordingAndSave() else {
            keyboard?.hide()
            startWithPermission()
        }
    }
    val canEdit = !state.isBusy && !(compact && confirmed)
    val scroll = rememberScrollState()
    // Показываем последний снимок вверху, не оставляем его за голосовой панелью
    // и полем текста. Другие вложения остаются в стандартном списке.
    val leadingScreenshot = if (compact) state.attachments.lastOrNull { it.isCapturedScreenshot } else null
    val otherAttachments = state.attachments.filterNot { it.id == leadingScreenshot?.id }
    LaunchedEffect(leadingScreenshot?.id) {
        if (leadingScreenshot != null) scroll.scrollTo(0)
    }
    BoxWithConstraints(modifier.then(if (compact) Modifier.wrapContentHeight() else Modifier.fillMaxSize()).imePadding()) {
    val availableHeight = maxHeight
    val fullDiameter = ((maxWidth - 40.dp) * 0.60f).coerceIn(176.dp, 224.dp)
    val shortScreen = !compact && availableHeight < fullDiameter + 480.dp
    Column(Modifier.fillMaxWidth()) {
    Column(
        modifier = Modifier
            .then(when {
                // Сначала измеряется нижняя кнопка, а прокручиваемая часть
                // занимает остаток высоты после клавиатуры и системных отступов.
                editorFooter -> Modifier.weight(1f, fill = !compact)
                compact -> Modifier.wrapContentHeight()
                else -> Modifier.fillMaxSize()
            })
            .verticalScroll(scroll)
            .then(if (compact || editorFooter) Modifier else Modifier.heightIn(min = availableHeight))
            .padding(horizontal = if (compact) 18.dp else 20.dp, vertical = 14.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(if (compact) 56.dp else if (shortScreen) 48.dp else 64.dp), contentAlignment = if (compact) Alignment.Center else Alignment.CenterStart) {
            if (compact) {
                Image(cat, contentDescription = "Catching", contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier.size(48.dp).clickable(onClick = onOpenApp).padding(2.dp))
                IconButton(onClick = onOpenSettings, modifier = Modifier.align(Alignment.CenterEnd).size(48.dp)) {
                    Icon(Icons.Default.Settings, "Настройки ассистента")
                }
            } else {
                Image(transparentLogo, contentDescription = "Catching",
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier.width(160.dp).height(48.dp))
            }
        }
        leadingScreenshot?.let { screenshot ->
            key(screenshot.id) {
                AttachmentCard(screenshot, state.attachments.indexOf(screenshot) + 1, state.attachments.size, canEdit, onRemove = { viewModel.removeAttachment(screenshot) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp))
                // Последний снимок и повторное действие видны вместе даже при низкой шторке.
                onScreenshot?.let { ScreenshotAction(it, enabled = !state.isBusy && !confirmed) }
            }
        }
        if (!compact && !editing) Spacer(Modifier.weight(1f))
        if (compact && !editorFooter) {
            VoiceControl(state, true, viewModel.canRecordAgainAfterCommit, onClick = { if (state.isRecording) viewModel.stopRecordingAndSave() else startWithPermission() })
        }
        if (!compact && !editorFooter) FullscreenVoiceControl(
            state, shortScreen = shortScreen, onClick = { if (state.isRecording) viewModel.stopRecordingAndSave() else startWithPermission() },
        )
        if (compact) {
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                val message = when {
                    state.handedOff -> "✓ Принято · сохраним и отправим"
                    state.localCommitted -> "✓ Сохранено на телефоне · ${formatSize(state.savedOriginalBytes)}"
                    else -> state.statusMessage.orEmpty()
                }
                val messageAlpha by animateFloatAsState(if (message.isBlank()) 0f else 1f, tween(180), label = "capture-status-fade")
                if (state.isRecording && !editorFooter) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    OutlinedButton(colors = ButtonDefaults.outlinedButtonColors(contentColor = ru.bruce.dispatcherinbox.ui.theme.CaptureAccent), onClick = viewModel::cancelRecording) { Text("Отменить запись") }
                    if (state.isError) Text(message, color = MaterialTheme.colorScheme.error)
                }
                else Text(message, modifier = Modifier.alpha(messageAlpha), style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (state.localCommitted || state.handedOff) FontWeight.Bold else FontWeight.Normal,
                    color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
        }
        // Полноэкранная форма не закрывается после локального сохранения: повтор нужен и после него.
        if ((!compact || !confirmed) && !state.isRecording) state.failedSaves.firstOrNull()?.let { id ->
            Text("Не удалось закончить обработку диктовки. Можно повторить сохранение.", color = MaterialTheme.colorScheme.error)
            OutlinedButton(colors = ButtonDefaults.outlinedButtonColors(contentColor = ru.bruce.dispatcherinbox.ui.theme.CaptureAccent), onClick = { viewModel.retryFailedSave(id) }, enabled = !state.isBusy) { Text("Повторить сохранение диктовки") }
        }
        if (!compact && state.isRecording && !editorFooter) OutlinedButton(colors = ButtonDefaults.outlinedButtonColors(contentColor = ru.bruce.dispatcherinbox.ui.theme.CaptureAccent), onClick = viewModel::cancelRecording, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Отменить запись") }
        if (!compact && !editing) Spacer(Modifier.height(if (shortScreen) 8.dp else 32.dp))
        if (compact) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface), onClick = { textExpanded = !textExpanded }, enabled = !state.isBusy && (!compact || !confirmed),
                modifier = Modifier.weight(1f)) { Icon(Icons.Default.Keyboard, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(if (textExpanded) "Скрыть" else "Текст") }
            OutlinedButton(colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface), onClick = { viewModel.beginFileSelection(); filePicker.launch("*/*") }, enabled = !state.isBusy && (!compact || !confirmed),
                modifier = Modifier.weight(1f)) { Icon(Icons.Default.AttachFile, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Файл") }
        }
        if (leadingScreenshot == null) {
            onScreenshot?.let { ScreenshotAction(it, enabled = !state.isBusy && !confirmed) }
        }
        } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedButton(
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                onClick = { textExpanded = !textExpanded }, enabled = !state.isBusy && (!compact || !confirmed),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).heightIn(min = 64.dp)
                    .semantics { contentDescription = if (textExpanded) "Свернуть поле текста" else "Добавить текст" },
            ) {
                Icon(Icons.Default.Description, null, Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text(if (textExpanded) "Скрыть" else "Текст", style = MaterialTheme.typography.titleMedium)
            }
            OutlinedButton(
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                onClick = { viewModel.beginFileSelection(); filePicker.launch("*/*") }, enabled = !state.isBusy && (!compact || !confirmed),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).heightIn(min = 64.dp),
            ) {
                Icon(Icons.Default.FolderOpen, null, Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text("Файл", style = MaterialTheme.typography.titleMedium)
            }
        }
        }
        if (textExpanded) {
            OutlinedTextField(
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    cursorColor = MaterialTheme.colorScheme.onSurface),
                value = state.text,
                onValueChange = viewModel::setText,
                enabled = !state.isBusy && (!compact || !confirmed),
                label = { Text("Что записать?") },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = if (compact) 84.dp else 108.dp, max = if (compact) 144.dp else 180.dp)
                    .focusRequester(focusRequester)
                    .semantics { contentDescription = "Поле текста" },
                shape = RoundedCornerShape(20.dp),
            )

        }

        if (!textExpanded && state.text.isNotBlank()) {
            Text("Текст: ${state.text}", maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state.attachments.isNotEmpty()) {
            DraftAttachments(state.attachments, otherAttachments, canEdit, viewModel::removeAttachment)
        }

        if (!compact) state.statusMessage?.let { message ->
            Text(message, modifier = Modifier.padding(vertical = 8.dp),
                color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!compact && !editing) Spacer(Modifier.weight(1f))
        Spacer(Modifier.height(if (compact) 18.dp else 8.dp))
    }
    if (editorFooter) {
        // Одна неподвижная строка над клавиатурой: количество вложений и раскрытие текста
        // не отбирают у человека возможность начать диктовку, остановить её или отменить.
        if (state.isRecording) RecordingLevelIndicator(state.measuredAtMs, state.recordingAmplitude, true,
            ru.bruce.dispatcherinbox.ui.theme.CaptureAccent, Modifier.align(Alignment.CenterHorizontally).width(120.dp).height(24.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(colors = ButtonDefaults.outlinedButtonColors(contentColor = ru.bruce.dispatcherinbox.ui.theme.CaptureAccent), onClick = recordingAction, enabled = !state.isBusy || state.isRecording,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .semantics { contentDescription = if (state.isRecording) "Остановить и сохранить" else "Начать запись" },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)) {
                Icon(if (state.isRecording) Icons.Default.Stop else Icons.Default.Mic, null, Modifier.size(20.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (state.isRecording) "Стоп · %02d:%02d".format(state.recordingSeconds / 60, state.recordingSeconds % 60) else "Голос")
            }
            if (state.isRecording) OutlinedButton(colors = ButtonDefaults.outlinedButtonColors(contentColor = ru.bruce.dispatcherinbox.ui.theme.CaptureAccent), onClick = viewModel::cancelRecording,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Отменить запись") }
            else CaptureSaveAction(state, viewModel::save, modifier = Modifier.weight(1f).heightIn(min = 48.dp))
        }
    }
    }
    if (compact) {
        IconButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 14.dp, top = 14.dp).size(48.dp),
        ) {
            Icon(Icons.Default.Close, "Закрыть ассистент")
        }
    }
    }
}

@Composable
private fun CaptureSaveAction(state: CaptureUiState, onSave: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onSave,
        enabled = !state.isBusy && !state.isRecording &&
            (state.text.isNotBlank() || state.attachments.isNotEmpty()),
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Text(if (state.isBusy) "Сохраняем…" else if (state.isError) "Повторить сохранение" else "Сохранить")
    }
}

internal const val ASSISTANT_SCREEN_CAPTURE_ACTION = "catching_assistant_screen_capture"

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun ScreenshotAction(onClick: () -> Unit, enabled: Boolean) {
    OutlinedButton(
        colors = ButtonDefaults.outlinedButtonColors(contentColor = ru.bruce.dispatcherinbox.ui.theme.CaptureAccent),
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .testTag(ASSISTANT_SCREEN_CAPTURE_ACTION)
            .semantics { testTagsAsResourceId = true },
    ) {
        Icon(Icons.Default.Image, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("Снимок экрана")
    }
}

@Composable
private fun FullscreenVoiceControl(state: CaptureUiState, shortScreen: Boolean, onClick: () -> Unit) {
    val accent = ru.bruce.dispatcherinbox.ui.theme.CaptureAccent
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val diameter = (maxWidth * 0.60f).coerceIn(176.dp, 224.dp)
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(diameter + if (shortScreen) 40.dp else 72.dp).background(
                    Brush.radialGradient(0f to accent.copy(alpha = 0.28f), 0.72f to accent.copy(alpha = 0.16f), 1f to Color.Transparent),
                ), contentAlignment = Alignment.Center,
            ) {
                Button(
                    onClick = onClick, enabled = state.isRecording || !state.isBusy, shape = CircleShape,
                    modifier = Modifier.size(diameter), contentPadding = PaddingValues(0.dp),
                    border = BorderStroke(3.dp, accent),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Color(0xFFF4EAFF)),
                ) {
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                        ru.bruce.dispatcherinbox.ui.theme.CaptureButtonTop,
                        ru.bruce.dispatcherinbox.ui.theme.CaptureButtonBottom,
                    ))), contentAlignment = Alignment.Center) {
                        Icon(if (state.isRecording) Icons.Default.Stop else Icons.Default.Mic,
                            if (state.isRecording) "Остановить и сохранить" else "Начать запись", Modifier.size(76.dp))
                    }
                }
            }
            RecordingLevelIndicator(state.measuredAtMs, state.recordingAmplitude, state.isRecording, accent,
                Modifier.fillMaxWidth(0.82f).height(if (shortScreen) 40.dp else 64.dp), barWidth = 3.dp)
            // Место таймера постоянно: старт и остановка не сдвигают основные действия.
            Box(Modifier.height(28.dp), contentAlignment = Alignment.Center) {
                if (state.isRecording) Text("%02d:%02d".format(state.recordingSeconds / 60, state.recordingSeconds % 60),
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun VoiceControl(state: CaptureUiState, compact: Boolean, canRecordAgainAfterCommit: Boolean, onClick: () -> Unit) {
    val amplitude = if (state.isRecording) state.recordingAmplitude else 0f
    val primary = ru.bruce.dispatcherinbox.ui.theme.CaptureAccent
    val saved = Color(0xFF72D397)
    val confirmed = state.handedOff || state.localCommitted
    val glow = if (confirmed) saved else primary
    val buttonTop by androidx.compose.animation.animateColorAsState(
        if (confirmed) Color(0xFF34734C) else Color(0xFFAF86E1), tween(220), label = "capture-button-top")
    val buttonBottom by androidx.compose.animation.animateColorAsState(
        if (confirmed) Color(0xFF1D4B31) else Color(0xFF604086), tween(220), label = "capture-button-bottom")
    val buttonBorder by androidx.compose.animation.animateColorAsState(
        if (confirmed) saved.copy(alpha = 0.85f) else primary.copy(alpha = 0.3f), tween(220), label = "capture-button-border")
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(if (compact) 132.dp else 156.dp).background(
            Brush.radialGradient(listOf(glow.copy(alpha = 0.10f + amplitude * 0.10f), Color.Transparent))),
            contentAlignment = Alignment.Center) {
            Button(onClick = onClick, enabled = (!confirmed || canRecordAgainAfterCommit) && (!state.isBusy || state.isRecording), shape = CircleShape,
                modifier = Modifier.size(if (compact) 88.dp else 100.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                border = BorderStroke(1.dp, buttonBorder),
                colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent,
                    contentColor = Color(0xFFF6EFFF))) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(buttonTop, buttonBottom))), contentAlignment = Alignment.Center) {
                    val iconState = when {
                        state.isRecording -> "recording"
                        state.isBusy -> "saving"
                        state.handedOff -> "accepted"
                        state.localCommitted -> "saved"
                        else -> "idle"
                    }
                    Crossfade(targetState = iconState, animationSpec = tween(180), label = "capture-stop-feedback") { visibleState ->
                        when (visibleState) {
                            "saving" -> CircularProgressIndicator(modifier = Modifier.size(30.dp).semantics { contentDescription = "Сохраняем запись" }, color = Color(0xFFF6EFFF), strokeWidth = 3.dp)
                            "accepted" -> Icon(Icons.Default.Check, "Принято · сохраним и отправим", Modifier.size(34.dp), tint = Color(0xFFD7F5DE))
                            "saved" -> Icon(Icons.Default.Check, "Сохранено на телефоне", Modifier.size(34.dp), tint = Color(0xFFD7F5DE))
                            "recording" -> Icon(Icons.Default.Stop, "Остановить и сохранить", Modifier.size(34.dp))
                            else -> Icon(Icons.Default.Mic, "Начать запись", Modifier.size(34.dp))
                        }
                    }
                }
            }
        }
        Text(if (state.isRecording) "%02d:%02d".format(state.recordingSeconds / 60, state.recordingSeconds % 60) else "Голос",
            style = MaterialTheme.typography.titleMedium)
        RecordingLevelIndicator(state.measuredAtMs, amplitude, state.isRecording, primary,
            Modifier.width(120.dp).height(24.dp), barWidth = 2.dp)

    }
}

private val AttachmentDraft.isCapturedScreenshot: Boolean
    get() = mimeType == "image/png" && originalName == "Снимок-экрана.png"

/** Несколько первых файлов сразу видны; весь комплект доступен без горизонтальных жестов. */
@Composable
private fun DraftAttachments(all: List<AttachmentDraft>, inline: List<AttachmentDraft>, enabled: Boolean,
    onRemove: (AttachmentDraft) -> Unit) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    val positions = remember(all) { all.mapIndexed { i, file -> file.id to i + 1 }.toMap() }
    val summary = remember(all) { all.groupingBy { attachmentTypeLabel(it.mimeType).substringBefore(" ·") }
        .eachCount().entries.joinToString(" · ") { (type, count) -> "$type: $count" } }
    Text("Вложения: ${all.size}", style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 12.dp))
    Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    inline.take(3).forEach { file -> key(file.id) {
        AttachmentCard(file, positions.getValue(file.id), all.size, enabled, { onRemove(file) },
            Modifier.fillMaxWidth().padding(top = 6.dp))
    } }
    if (all.size > 3) OutlinedButton(colors = ButtonDefaults.outlinedButtonColors(contentColor = ru.bruce.dispatcherinbox.ui.theme.CaptureAccent), onClick = { showAll = true },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text("Все вложения (${all.size})")
    }
    if (showAll) androidx.compose.material3.AlertDialog(
        onDismissRequest = { showAll = false },
        title = { Text("Вложения: ${all.size}") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(all, key = { it.id }) { file ->
                    AttachmentCard(file, positions.getValue(file.id), all.size, enabled, { onRemove(file) }, fullDetails = true)
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(colors = ButtonDefaults.textButtonColors(contentColor = ru.bruce.dispatcherinbox.ui.theme.CaptureAccent), onClick = { showAll = false }) { Text("Закрыть список") } },
    )
}

@Composable
private fun AttachmentCard(draft: AttachmentDraft, position: Int, total: Int, enabled: Boolean,
    onRemove: () -> Unit, modifier: Modifier = Modifier.fillMaxWidth(), fullDetails: Boolean = false) {
    Card(modifier = modifier, shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Row(modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val thumb by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, draft.id, draft.localPath) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { attachmentThumbnail(draft) }
            }
            val preview = thumb
            if (draft.isCapturedScreenshot) LaunchedEffect(preview) {
                if (ru.bruce.dispatcherinbox.BuildConfig.DEBUG && preview != null)
                    android.util.Log.i("CatchingProjection", "ui_thumbnail_decoded")
            }
            Box(Modifier.size(if (draft.isCapturedScreenshot) 64.dp else 48.dp),
                contentAlignment = Alignment.Center) {
                if (preview != null) Image(preview.asImageBitmap(),
                    contentDescription = if (draft.isCapturedScreenshot) "Предпросмотр снимка" else "Предпросмотр вложения $position",
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit, modifier = Modifier.fillMaxSize())
                else Icon(attachmentIcon(draft.mimeType), null, Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text("$position/$total · ${draft.originalName ?: "Вложение"}", maxLines = if (fullDetails) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text("${attachmentTypeLabel(draft.mimeType)} · ${formatSize(draft.sizeBytes).replace(' ', '\u00A0')}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove, enabled = enabled,
                modifier = Modifier.size(48.dp).semantics { contentDescription = "Убрать вложение $position: ${draft.originalName ?: "файл"}" }) {
                Icon(Icons.Default.Close, contentDescription = null)
            }
        }
    }
}

/** Читаем маленькое изображение, а не оригинал в полном разрешении; файлы не меняются. */
private fun attachmentThumbnail(draft: AttachmentDraft): android.graphics.Bitmap? {
    val mime = draft.mimeType.orEmpty()
    val file = java.io.File(draft.localPath)
    if (!file.isFile || (!mime.startsWith("image/") && !mime.startsWith("video/"))) return null
    return try {
        if (mime.startsWith("video/")) {
            if (android.os.Build.VERSION.SDK_INT < 27) return null
            val media = android.media.MediaMetadataRetriever()
            try {
                media.setDataSource(file.path)
                media.getScaledFrameAtTime(-1, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 128, 128)
            } finally { media.release() }
        } else if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(file)) { decoder, info, _ ->
                val max = maxOf(info.size.width, info.size.height)
                val ratio = minOf(1f, 160f / max.coerceAtLeast(1))
                decoder.setTargetSize((info.size.width * ratio).toInt().coerceAtLeast(1),
                    (info.size.height * ratio).toInt().coerceAtLeast(1))
            }
        } else {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.path, opts)
            var sample = 1
            while (maxOf(opts.outWidth, opts.outHeight) / sample > 160) sample *= 2
            opts.inJustDecodeBounds = false; opts.inSampleSize = sample
            android.graphics.BitmapFactory.decodeFile(file.path, opts)
        }
    } catch (_: Exception) { null } // Повреждённый или неподдерживаемый формат: значок типа вместо превью.
}

@Composable
private fun RecentJournal(
    items: List<InboxItemWithAttachments>,
    driveConnected: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Недавние записи", style = MaterialTheme.typography.titleSmall)
            if (items.isNotEmpty()) {
                Text(
                    "${items.size} посл.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (items.isEmpty()) {
            Text(
                "После сохранения здесь появится краткий журнал",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            items.forEach { entry -> RecentItemCard(entry, driveConnected) }
        }
    }
}

@Composable
private fun RecentItemCard(entry: InboxItemWithAttachments, driveConnected: Boolean) {
    val item = entry.item
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                recentItemIcon(entry),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp),
            ) {
                Text(
                    recentSummary(entry),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "${recentTypeLabel(entry)} · ${formatTime(item.createdAt)}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusBadge(item.status, driveConnected)
        }
    }
}

@Composable
private fun StatusBadge(status: String, driveConnected: Boolean) {
    val delivery = ru.bruce.dispatcherinbox.ui.deliveryStatus(status, driveConnected)
    val label = delivery.label
    val color = if (delivery.isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    Surface(color = color, shape = RoundedCornerShape(9.dp)) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

private fun attachmentIcon(mimeType: String?): ImageVector = when {
    mimeType?.startsWith("image/") == true -> Icons.Default.Image
    mimeType?.startsWith("video/") == true -> Icons.Default.Movie
    mimeType?.startsWith("audio/") == true -> Icons.Default.Audiotrack
    mimeType == "application/pdf" || mimeType?.startsWith("text/") == true -> Icons.Default.Description
    else -> Icons.Default.AttachFile
}

private fun recentItemIcon(entry: InboxItemWithAttachments): ImageVector =
    if (entry.attachments.isEmpty()) Icons.Default.Description
    else attachmentIcon(entry.attachments.first().mimeType)

private fun attachmentTypeLabel(mimeType: String?): String {
    val category = when {
        mimeType?.startsWith("image/") == true -> "Изображение"
        mimeType?.startsWith("video/") == true -> "Видео"
        mimeType?.startsWith("audio/") == true -> "Аудио"
        mimeType == "application/pdf" -> "Документ"
        mimeType?.startsWith("text/") == true -> "Документ"
        else -> "Файл"
    }
    val subtype = mimeType?.substringAfter('/')?.uppercase(Locale.ROOT)?.take(12)
    return if (subtype.isNullOrBlank()) category else "$category · $subtype"
}

private fun recentSummary(entry: InboxItemWithAttachments): String {
    entry.item.text?.takeIf { it.isNotBlank() }?.let { return it }
    val first = entry.attachments.firstOrNull()?.originalName ?: "Запись без названия"
    val remaining = entry.attachments.size - 1
    return if (remaining > 0) "$first и еще $remaining" else first
}

private fun recentTypeLabel(entry: InboxItemWithAttachments): String {
    voiceOrMixedEntryLabel(entry)?.let { return it }
    if (entry.attachments.isNotEmpty()) return attachmentTypeLabel(entry.attachments.first().mimeType)
    return "Текст"
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f МБ", bytes / 1024.0 / 1024.0)
    bytes >= 1024 -> String.format(Locale.getDefault(), "%.0f КБ", bytes / 1024.0)
    else -> "$bytes Б"
}

private val journalTimeFormatter = DateTimeFormatter.ofPattern("dd.MM HH:mm")
    .withZone(ZoneId.systemDefault())

private fun formatTime(timestamp: Long): String = journalTimeFormatter.format(Instant.ofEpochMilli(timestamp))

@Composable
private fun RecordingLevelIndicator(
    measuredAtMs: Long, level: Float, recording: Boolean, color: Color,
    modifier: Modifier = Modifier.width(120.dp).height(24.dp),
    barWidth: androidx.compose.ui.unit.Dp = 2.dp,
) {
    val ribbon = remember(recording) { WaveRibbon() }
    val observed by androidx.compose.runtime.rememberUpdatedState(measuredAtMs to level)
    var frame by remember(recording) { androidx.compose.runtime.mutableLongStateOf(0L) }
    LaunchedEffect(recording) {
        if (recording) while (true) androidx.compose.runtime.withFrameNanos {
            val now = android.os.SystemClock.uptimeMillis()
            ribbon.frame(now, observed.first, observed.second)
            frame = now
        }
    }
    Canvas(modifier.semantics {
        contentDescription = "Уровень микрофона"
        stateDescription = if (recording) "Запись · ${(level * 100).toInt()}%" else "Запись остановлена"
    }) {
        val slot = size.width / RecordingLevelMeter.HISTORY_SIZE
        drawLine(color.copy(alpha = 0.2f), androidx.compose.ui.geometry.Offset(0f, size.height / 2),
            androidx.compose.ui.geometry.Offset(size.width, size.height / 2), strokeWidth = 1.dp.toPx())
        if (recording && frame > 0) repeat(RecordingLevelMeter.HISTORY_SIZE) { index ->
            val value = ribbon.height(index)
            if (value > 0f) {
                val height = (value.coerceIn(0f, 1f) * size.height * 0.92f).coerceAtLeast(1.dp.toPx())
                drawRoundRect(color.copy(alpha = 0.85f),
                    topLeft = androidx.compose.ui.geometry.Offset(index * slot + (slot - barWidth.toPx()) / 2, (size.height - height) / 2),
                    size = androidx.compose.ui.geometry.Size(barWidth.toPx(), height),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.dp.toPx()))
            }
        }
    }
}
