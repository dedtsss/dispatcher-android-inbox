package ru.bruce.dispatcherinbox

import android.os.Process
import android.util.AtomicFile
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.junit.runner.Result
import org.junit.runner.notification.RunListener

/** Explicit opt-in for the synthetic, emulator-only process death scenario. */
class CaptureRestartStopListener : RunListener() {
    override fun testRunFinished(result: Result) {
        val expected = InstrumentationRegistry.getArguments().getString("captureRestartExpectedCount")?.toInt()
            ?: return
        if (!result.wasSuccessful() || result.runCount != expected ||
            result.ignoreCount != 0 || result.assumptionFailureCount != 0
        ) return

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        check(androidx.test.uiautomator.UiDevice.getInstance(instrumentation)
            .executeShellCommand("getprop ro.kernel.qemu").trim() == "1")
        val context = instrumentation.targetContext
        val pid = Process.myPid()
        val prefs = context.getSharedPreferences("ожидающая-диктовка", 0)
        check(prefs.getInt("pid", -1) == pid)
        val id = checkNotNull(prefs.getString("id", null))
        val workId = checkNotNull(prefs.getString("workId", null))
        val attempts = prefs.getInt("workAttempts", -1)
        val state = checkNotNull(runBlocking { CaptureRestartTrace.record(context, "seed-before-force-stop", id) })
        val work = checkNotNull(state.work?.singleOrNull())
        check(work.id.toString() == workId && work.state == WorkInfo.State.RUNNING &&
            work.runAttemptCount == attempts && attempts > 0) { "Исходная работа перестала быть RUNNING до force-stop" }
        check(state.pending && !state.failureMarker && state.roomExists == false)

        // Publish only after all selected tests passed and the exact durable capture is still RUNNING.
        val dir = File(context.getExternalFilesDir(null), "catching-evidence")
        val ready = AtomicFile(File(dir, "restart-ready.txt"))
        val stream = ready.startWrite()
        try {
            stream.write("$pid $expected $workId ${state.elapsed}\n".toByteArray())
            ready.finishWrite(stream)
        } catch (error: Exception) {
            ready.failWrite(stream)
            throw error
        }
        Log.i(CaptureRestartTrace.TAG, "phase=ready-to-force-stop pid=$pid tests=$expected work=$workId")
        // Keep the instrumentation alive, otherwise the runner can kill the target process itself.
        // No app/test hook is released: the isolated AVD shell terminates this process.
        CountDownLatch(1).await()
    }
}
