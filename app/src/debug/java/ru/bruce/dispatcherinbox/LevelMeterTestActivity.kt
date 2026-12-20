package ru.bruce.dispatcherinbox

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import ru.bruce.dispatcherinbox.data.InboxSource
import ru.bruce.dispatcherinbox.ui.capture.CaptureScreen
import ru.bruce.dispatcherinbox.ui.capture.CaptureViewModel
import ru.bruce.dispatcherinbox.ui.theme.DispatcherInboxTheme

/** Только debug: управляемый пик для UI-проверки. Аудио по-прежнему пишет настоящий MediaRecorder. */
class LevelMeterTestActivity : ComponentActivity() {
    var testPeak: Int = 0
    private val trace = ArrayDeque<Int>()

    fun playPeaks(peaks: List<Int>) {
        trace.clear()
        trace.addAll(peaks)
        testPeak = 0
    }

    val measuredPeaks = mutableListOf<Int>()
    lateinit var model: CaptureViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as DispatcherApplication).container
        model = androidx.lifecycle.ViewModelProvider(this, object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                CaptureViewModel(application, container.inboxRepository, container.settingsRepository, InboxSource.MANUAL,
                    amplitudeSource = { (trace.removeFirstOrNull() ?: testPeak).also { measuredPeaks.add(it) } }) as T
        })[CaptureViewModel::class.java]
        setContent {
            DispatcherInboxTheme {
                Surface {
                    if (intent.getBooleanExtra(EXTRA_COMPACT, false)) {
                        // Тот же компактный CaptureScreen, без окон системного согласия.
                        Box(Modifier.fillMaxSize().padding(horizontal = 18.dp), contentAlignment = Alignment.BottomCenter) {
                            Surface(modifier = Modifier.widthIn(max = 400.dp), color = Color(0xFF202127)) {
                                CaptureScreen(model, forceVoiceStart = false, onClose = ::finish, compact = true)
                            }
                        }
                    } else {
                        CaptureScreen(model, forceVoiceStart = false, onClose = ::finish)
                    }
                }
            }
        }
    }

    companion object { const val EXTRA_COMPACT = "compactLevelFixture" }
}
