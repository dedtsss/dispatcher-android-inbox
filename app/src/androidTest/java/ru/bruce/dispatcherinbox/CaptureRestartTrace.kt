package ru.bruce.dispatcherinbox

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import ru.bruce.dispatcherinbox.capture.CaptureOutbox

/** Только испытательный APK: состояние одной синтетической записи, без текста, аудио или путей к оригиналам. */
internal object CaptureRestartTrace {
    const val TAG = "CatchingRestartTrace"

    data class Snapshot(
        val elapsed: Long,
        val pending: Boolean,
        val failureMarker: Boolean,
        val roomExists: Boolean?,
        val work: List<WorkInfo>?,
    )

    suspend fun record(context: Context, phase: String, id: String): Snapshot? {
        try {
            val requestedAt = SystemClock.elapsedRealtime()
            val work = withTimeoutOrNull(1500) {
                WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("capture-save-$id").first()
            }
            val workObservedAt = SystemClock.elapsedRealtime()
            val app = context.applicationContext as DispatcherApplication
            val rowExists = withTimeoutOrNull(1000) { app.container.dao.getById(id) != null }
            val pending = CaptureOutbox.pending(context, "assistant", id).baseFile.isFile
            val failure = File(context.filesDir, "capture-save-failed-$id").isFile
            val jobs = work?.joinToString { job ->
                "${job.id}:${job.state},attempts=${job.runAttemptCount},stopReason=${job.stopReason}," +
                    "nextScheduleTimeMillis=${job.nextScheduleTimeMillis},outputKeys=${job.outputData.keyValueMap.keys}"
            } ?: "не прочитано"
            val line = "phase=$phase pid=${Process.myPid()} requestedElapsed=$requestedAt observedElapsed=$workObservedAt " +
                "pending=$pending failureMarker=$failure room=$rowExists work=[$jobs]"
            Log.i(TAG, line)
            val proof = File(context.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
            File(proof, "restart-trace-$phase.txt").writeText("$line\n")
            return Snapshot(workObservedAt, pending, failure, rowExists, work)
        } catch (error: Exception) {
            // Отсутствие телеметрии не меняет исход исходного сценария.
            Log.w(TAG, "phase=$phase traceUnavailable=${error.javaClass.simpleName}")
            return null
        }
    }
}
