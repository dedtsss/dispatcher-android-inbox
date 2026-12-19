package ru.bruce.dispatcherinbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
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
        val recovered = kotlinx.coroutines.withTimeout(15000) { dao.observeAll().first { rows -> rows.any { it.item.id == id } } }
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
