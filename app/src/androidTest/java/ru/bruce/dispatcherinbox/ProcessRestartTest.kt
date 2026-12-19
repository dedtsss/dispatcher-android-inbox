package ru.bruce.dispatcherinbox

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.bruce.dispatcherinbox.capture.CaptureOutbox
import ru.bruce.dispatcherinbox.data.InboxStatus
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class ProcessRestartTest {
    @Test fun pendingAudioIsRecoveredOnceAfterForceStop() = runBlocking<Unit> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = ctx.getSharedPreferences("ожидающая-диктовка", 0)
        val id = checkNotNull(prefs.getString("id", null))
        assertNotEquals("Нужен новый процесс, не пересозданная Activity", prefs.getInt("pid", -1), android.os.Process.myPid())
        assertNull(ctx.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork)
        val dao = (ctx.applicationContext as DispatcherApplication).container.dao
        val pending = CaptureOutbox.pending(ctx, "assistant", id).baseFile
        val pendingBeforeOpen = pending.isFile
        // Начинаем чтение сразу в новом PID, но не ждём диагностику перед обычным открытием.
        launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { CaptureRestartTrace.record(ctx, "first-new-process", id) }
        val start = SystemClock.elapsedRealtime()
        val intent = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // После Force Stop воспроизводим обычное явное открытие приложения. Сам переход
        // не ставит сохранение на повтор и не отправляет запись: ждём штатное восстановление.
        android.util.Log.i(CaptureRestartTrace.TAG, "phase=request-main pid=${android.os.Process.myPid()} " +
            "requestedElapsed=${SystemClock.elapsedRealtime()}")
        ActivityScenario.launch<MainActivity>(intent).use {
            val observationStart = SystemClock.elapsedRealtime()
            val seedWorkId = checkNotNull(prefs.getString("workId", null))
            val seedAttempts = prefs.getInt("workAttempts", -1)
            assertTrue("До force-stop должен был начаться первый запуск Worker", seedAttempts > 0)
            val manager = WorkManager.getInstance(ctx)
            val proof = File(File(ctx.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() },
                "restart-pending-capture.txt")
            fun report(line: String) {
                android.util.Log.i("CatchingRestartTest", line)
                proof.appendText("$line\n")
            }
            val workInfo = manager.getWorkInfosForUniqueWorkFlow("capture-save-$id")
            fun describe(works: List<WorkInfo>?): String {
                val now = System.currentTimeMillis()
                return works?.joinToString { work ->
                    val next = work.nextScheduleTimeMillis
                    val schedule = if (next == Long.MAX_VALUE) "нет"
                        else "$next (через ${(next - now).coerceAtLeast(0)}мс)"
                    "${work.state}(attempts=${work.runAttemptCount}, beforeStop=${work.id.toString() == seedWorkId}, nextScheduleTimeMillis=$schedule)"
                } ?: "не прочитано"
            }
            val allRecords = dao.observeAll()
            suspend fun awaitRecord(limit: Long) =
                withTimeoutOrNull(limit) { allRecords.first { all -> all.any { it.item.id == id } } }

            var rows = awaitRecord(15000)
            val fastElapsed = SystemClock.elapsedRealtime() - observationStart
            val roomWithin15s = rows != null
            val initialWork = withTimeoutOrNull(3000) { workInfo.first() }
            report("Окно 15с: Room=$roomWithin15s, наблюдение=${fastElapsed}мс, открытие=${observationStart - start}мс, " +
                "журнал до открытия=$pendingBeforeOpen, сейчас=${pending.isFile}, attemptsBeforeStop=$seedAttempts, " +
                "WorkManager=[${describe(initialWork)}]")
            if (!roomWithin15s) {
                val snapshotBudget = minOf(3000, 60000 - (SystemClock.elapsedRealtime() - observationStart))
                // Room мог зафиксировать запись, пока мы снимали состояние WorkManager.
                if (snapshotBudget > 0) rows = withTimeoutOrNull(snapshotBudget) { allRecords.first() }
                    ?.takeIf { all -> all.any { it.item.id == id } }
                if (rows != null) {
                    report("Точная запись найдена контрольным чтением Room после порога 15с")
                } else {
                    val remaining = 60000 - (SystemClock.elapsedRealtime() - observationStart)
                    val wallNow = System.currentTimeMillis()
                    val retry = initialWork?.firstOrNull { work ->
                        val sameWork = work.id.toString() == seedWorkId
                        when (work.state) {
                            WorkInfo.State.ENQUEUED -> (!sameWork || work.runAttemptCount >= seedAttempts) &&
                                work.nextScheduleTimeMillis != Long.MAX_VALUE &&
                                (work.nextScheduleTimeMillis - wallNow).coerceAtLeast(0) < remaining
                            WorkInfo.State.RUNNING -> work.runAttemptCount > (if (sameWork) seedAttempts else 0)
                            else -> false
                        }
                    }
                    if (retry != null && remaining > 0) {
                        report("Повтор подтверждён: ${describe(listOf(retry))}; осталось ${remaining}мс до верхней границы 60с")
                        // Никакой новой постановки работы: ждём уже наблюдаемую штатную попытку.
                        rows = awaitRecord(remaining)
                    } else {
                        report("Штатный повтор в пределах 60с не подтверждён; продления ожидания нет")
                    }
                }
            }
            val observationMs = SystemClock.elapsedRealtime() - observationStart
            val marker = File(ctx.filesDir, "capture-save-failed-$id")
            val failure = runCatching { marker.takeIf { f -> f.isFile }?.readText() }
                .getOrNull()?.takeIf { it.matches(Regex("[A-Za-z0-9_$]+")) } ?: "нет"
            val finalWork = if (roomWithin15s) initialWork else withTimeoutOrNull(3000) { workInfo.first() }
            val phase = "Итог: Room=${rows != null}, RoomВПервые15с=$roomWithin15s, наблюдение=${observationMs}мс, " +
                "журнал=${pending.isFile}, WorkManager=[${describe(finalWork)}], признак ошибки=$failure"
            report(phase)
            val recovered = checkNotNull(rows) { "Не восстановилась точная запись после force-stop. $phase" }
                .single { it.item.text == prefs.getString("marker", null) }
            assertEquals(id, recovered.item.id)
            assertEquals(InboxStatus.QUEUED, recovered.item.status)
            assertNull(recovered.item.remoteId)
            val voice = recovered.attachments.single()
            val exact = MessageDigest.getInstance("SHA-256").digest(File(voice.localPath).readBytes())
                .joinToString("") { "%02x".format(it) }
            assertEquals(prefs.getString("sha256", null), exact)
            assertEquals(exact, voice.checksum)
        }
    }

    @Test fun originalsAndQueueSurviveForceStop() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as DispatcherApplication
        val container = app.container
        val all = container.dao.observeAll().first()
        val marker = all.single { it.item.text == "process-restart-marker" }
        assertEquals(InboxStatus.QUEUED, marker.item.status)
        assertArrayEquals(byteArrayOf(0, 1, -1, 10, 42), File(marker.attachments.single().localPath).readBytes())
        assertEquals("reserved-id", container.dao.driveId("test/account/item"))
        assertTrue(all.size >= 7)
        all.flatMap { it.attachments }.forEach { attachment ->
            val file = File(attachment.localPath)
            assertTrue(file.isFile)
            val checksum = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals(attachment.checksum, checksum)
        }
    }
}
