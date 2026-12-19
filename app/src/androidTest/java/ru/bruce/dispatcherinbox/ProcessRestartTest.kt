package ru.bruce.dispatcherinbox

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import androidx.test.platform.app.InstrumentationRegistry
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
        val start = SystemClock.elapsedRealtime()
        val intent = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // После Force Stop воспроизводим обычное явное открытие приложения. Сам переход
        // не ставит сохранение на повтор и не отправляет запись: ждём штатное восстановление.
        ActivityScenario.launch<MainActivity>(intent).use {
            val rows = withTimeoutOrNull(15000) { dao.observeAll().first { rows -> rows.any { it.item.id == id } } }
            val waitedMs = SystemClock.elapsedRealtime() - start
            val persistedWork = withTimeoutOrNull(3000) {
                WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow("capture-save-$id").first()
            }?.joinToString { work ->
                "${work.state}(attempts=${work.runAttemptCount}, beforeStop=${work.id.toString() == prefs.getString("workId", null)})"
            } ?: "не прочитано"
            val marker = File(ctx.filesDir, "capture-save-failed-$id")
            val failure = runCatching { marker.takeIf { f -> f.isFile }?.readText() }
                .getOrNull()?.takeIf { it.matches(Regex("[A-Za-z0-9_$]+")) } ?: "нет"
            val phase = "После force-stop и открытия: новое приложение, вне сети, elapsedMs=$waitedMs, " +
                "журнал до открытия=$pendingBeforeOpen, сейчас=${pending.isFile}, WorkManager=[$persistedWork], " +
                "признак ошибки=$failure, Room=${rows != null}"
            android.util.Log.i("CatchingRestartTest", phase)
            val proof = File(ctx.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
            File(proof, "restart-pending-capture.txt").writeText("$phase\n")
            val recovered = checkNotNull(rows) { "Не восстановилась точная запись за 15 с. $phase" }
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
