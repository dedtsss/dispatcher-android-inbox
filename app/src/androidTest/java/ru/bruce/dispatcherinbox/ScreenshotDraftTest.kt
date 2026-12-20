package ru.bruce.dispatcherinbox

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import ru.bruce.dispatcherinbox.data.*
import ru.bruce.dispatcherinbox.ui.capture.CaptureSession
import java.io.File

class ScreenshotDraftTest {
    @Test fun explicitFrameSurvivesOnlyAsDraftAndLateFrameIsIgnored() = runBlocking<Unit> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(ctx.cacheDir, "qa-shot-" + java.util.UUID.randomUUID()).apply { mkdirs() }
        val wrapped = object : ContextWrapper(ctx) { override fun getFilesDir(): File = root }
        val app = object : Application() { init { attachBaseContext(wrapped) } }
        val db = Room.inMemoryDatabaseBuilder(ctx, InboxDatabase::class.java).build()
        val live = (ctx.applicationContext as DispatcherApplication).container
        val repository = InboxRepository(db.inboxDao(), AttachmentStore(wrapped), InboxItemFactory(), live.syncScheduler)
        fun session() = CaptureSession(app, repository, live.settingsRepository, InboxSource.ASSISTANT)
        try {
            val first = withContext(Dispatchers.Main) { session() }
            val nonce = withContext(Dispatchers.Main) { first.setText("Проверка"); first.beginScreenshot()!! }
            withContext(Dispatchers.Main) { first.finishScreenshot(nonce, null, "Отклонено") }
            assertTrue(first.state.first { it.text == "Проверка" && !it.isBusy }.attachments.isEmpty())
            val next = withContext(Dispatchers.Main) {
                val n = first.beginScreenshot()!!
                first.finishScreenshot(n, Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888), null)
                n
            }
            val shot = withTimeout(5000) { first.state.first { it.attachments.size == 1 && !it.isBusy }.attachments.single() }
            val late = Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888)
            withContext(Dispatchers.Main) { first.finishScreenshot(next, late, null) }
            assertTrue(late.isRecycled)
            assertTrue(File(shot.localPath).isFile)
            val restored = withContext(Dispatchers.Main) { session() }
            val state = withTimeout(5000) { restored.state.first { it.text == "Проверка" } }
            assertEquals(listOf(shot.id),state.attachments.map { it.id })
            assertTrue(db.inboxDao().observeAll().first().isEmpty())
            withContext(Dispatchers.Main) { restored.removeAttachment(shot) }
            withTimeout(5000) { restored.state.first { it.attachments.isEmpty() && !it.isBusy && it.text == "Проверка" } }
            assertFalse(File(shot.localPath).exists())
            assertTrue(db.inboxDao().observeAll().first().isEmpty())
        } finally { db.close(); root.deleteRecursively() }
    }
}
