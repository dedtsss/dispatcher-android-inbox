package ru.bruce.dispatcherinbox.assistant

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.launch
import ru.bruce.dispatcherinbox.DispatcherApplication
import ru.bruce.dispatcherinbox.data.InboxSource
import ru.bruce.dispatcherinbox.ui.capture.CaptureScreen
import ru.bruce.dispatcherinbox.ui.capture.CaptureViewModel
import ru.bruce.dispatcherinbox.ui.theme.DispatcherInboxTheme

class AssistantEntryActivity : ComponentActivity() {
    internal var captureModel: CaptureViewModel? by mutableStateOf(null)
        private set
    private var surfaceGeneration = 0

    private var screenToken by mutableStateOf<String?>(null)
    private var consentToken: String? = null
    private var grant: Intent? = null
    private var startedFrame = false
    private var resumed = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val consent = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        val id = consentToken ?: return@registerForActivityResult
        consentToken = null
        if (screenToken != id) return@registerForActivityResult
        projectionEvent("consent_activity_result=${if (result.resultCode == RESULT_OK && result.data != null) "granted" else "declined"}")
        if (result.resultCode != RESULT_OK || result.data == null) {
            FrameRequest.finish(id, null, FrameEnd.DECLINED)
        } else { grant = result.data; scheduleFrame() }
    }

    private fun requestFrame(model: CaptureViewModel) {
        if (screenToken != null || consentToken != null || FrameRequest.id != null) return
        val id = model.beginScreenshot() ?: return
        screenToken = id
        FrameRequest.open(id, { resumed && hasWindowFocus() && model.wantsScreenshot(id) && !isFinishing }) { frame, reason ->
            screenToken = null; grant = null; startedFrame = false
            handler.removeCallbacksAndMessages(null)
            model.finishScreenshot(id, frame, reason)
        }
        try {
            val manager = getSystemService(android.media.projection.MediaProjectionManager::class.java)
            consentToken = id
            consent.launch(manager.createScreenCaptureIntent())
            projectionEvent("consent_dialog_requested")
            handler.postDelayed({ if (screenToken == id) FrameRequest.finish(id, null, FrameEnd.CONSENT_TIMEOUT) }, 60_000)
        } catch (_: Exception) { consentToken = null; FrameRequest.finish(id, null, FrameEnd.DIALOG_ERROR) }
    }

    private fun scheduleFrame() {
        val id = screenToken ?: return
        if (grant == null || startedFrame) return
        projectionEvent("consent_ready resumed=$resumed focused=${hasWindowFocus()}")
        if (!resumed || !hasWindowFocus()) return
        // Диалог согласия и наша нижняя панель должны исчезнуть до запроса единственного кадра.
        handler.postDelayed({
            val data = grant
            if (data != null && !startedFrame && screenToken == id && FrameRequest.live(id)) {
                grant = null; startedFrame = true
                projectionEvent("service_requested")
                try { startForegroundService(Intent(this, SingleFrameService::class.java).putExtra("request", id).putExtra("grant", data)) }
                catch (e: Exception) { projectionEvent("failure=start_service type=${e.javaClass.simpleName}"); FrameRequest.finish(id, null, FrameEnd.START_ERROR) }
            }
        }, 320)
    }

    override fun onResume() { super.onResume(); resumed = true; scheduleFrame() }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) scheduleFrame() else if (startedFrame) abortFrame("focus")
    }
    private fun abortFrame(cause: String) {
        val id = screenToken ?: return
        projectionEvent("context_lost=$cause")
        if (startedFrame) stopService(Intent(this, SingleFrameService::class.java))
        FrameRequest.finish(id, null, FrameEnd.CONTEXT_LOST)
    }
    override fun onPause() { resumed = false; if (startedFrame || grant != null) abortFrame("pause"); super.onPause() }
    override fun onDestroy() { abortFrame("destroy"); handler.removeCallbacksAndMessages(null); super.onDestroy() }

    private fun openSurface() {
        val container = (application as DispatcherApplication).container
        val provider = ViewModelProvider(this, CaptureViewModel.Factory(
            application, container.inboxRepository, container.settingsRepository, InboxSource.ASSISTANT,
        ))
        captureModel = if (surfaceGeneration == 0) provider[CaptureViewModel::class.java]
            else provider["assistant-surface-$surfaceGeneration", CaptureViewModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        surfaceGeneration = savedInstanceState?.getInt("assistant-surface") ?: 0
        openSurface()
        setContent {
            DispatcherInboxTheme {
                val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                captureModel?.takeIf { screenToken == null }?.let { model ->
                    key(surfaceGeneration) {
                        AssistantCaptureSheet(
                            viewModel = model,
                            stateHolder = holder,
                            surfaceId = surfaceGeneration,
                            onScreenshot = { requestFrame(model) },
                            onDismiss = { if (captureModel === model) finish() },
                            onOpenApp = { destination ->
                                if (captureModel === model) {
                                    startActivity(Intent(this, ru.bruce.dispatcherinbox.MainActivity::class.java)
                                        .putExtra("destination", destination)
                                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                                    finish()
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // singleTop может доставить новый вызов, пока старая панель ещё скрывается.
        // Незаконченную запись оставляем той же, законченную панель заменяем.
        if (captureModel?.isFinishedAssistantCapture == true && !isFinishing) {
            surfaceGeneration++
            openSurface()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("assistant-surface", surfaceGeneration)
        super.onSaveInstanceState(outState)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssistantCaptureSheet(
    viewModel: CaptureViewModel,
    stateHolder: androidx.compose.runtime.saveable.SaveableStateHolder,
    surfaceId: Int,
    onDismiss: () -> Unit,
    onOpenApp: (String) -> Unit,
    onScreenshot: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val closeAfterHide: () -> Unit = {
        scope.launch {
            sheetState.hide()
            onDismiss()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = 400.dp,
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
        containerColor = Color.Transparent,
        scrimColor = Color.Black.copy(alpha = 0.32f),
        dragHandle = null,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(32.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(32.dp),
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 8.dp,
            shadowElevation = 10.dp,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
        ) {
            androidx.compose.foundation.layout.Box(
                Modifier.background(Brush.verticalGradient(listOf(Color(0xFF23242C), Color(0xFF17181E))))
            ) {
                // При снимке старый Dialog полностью удаляется. Новый должен открыться
                // с новым состоянием шторки, а редактор сохраняет форму/поле отдельно.
                stateHolder.SaveableStateProvider(surfaceId) {
                    CaptureScreen(
                        viewModel = viewModel,
                        forceVoiceStart = false,
                        onClose = closeAfterHide,
                        compact = true,
                        onScreenshot = onScreenshot,
                        onOpenApp = { onOpenApp("capture") },
                        onOpenSettings = { onOpenApp("settings") },
                    )
                }

                androidx.compose.foundation.layout.Box(
                    Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.10f))
                )
            }
        }
    }
}
