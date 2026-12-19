package ru.bruce.dispatcherinbox

import android.app.Application
import kotlinx.coroutines.launch
import androidx.room.Room
import ru.bruce.dispatcherinbox.data.AttachmentStore
import ru.bruce.dispatcherinbox.data.InboxDao
import ru.bruce.dispatcherinbox.data.InboxDatabase
import ru.bruce.dispatcherinbox.data.InboxItemFactory
import ru.bruce.dispatcherinbox.data.InboxRepository
import ru.bruce.dispatcherinbox.data.SettingsRepository
import ru.bruce.dispatcherinbox.drive.*
import ru.bruce.dispatcherinbox.sync.SyncItemProcessor
import ru.bruce.dispatcherinbox.sync.SyncScheduler

class DispatcherApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            SyncScheduler(this@DispatcherApplication, container.settingsRepository).repair()
            listOf(ru.bruce.dispatcherinbox.data.InboxSource.ASSISTANT, ru.bruce.dispatcherinbox.data.InboxSource.MANUAL).forEach { source ->
                val captureJournal = java.io.File(filesDir, "capture-$source.json")
                if (captureJournal.exists()) runCatching {
                    val json = android.util.AtomicFile(captureJournal).openRead().use {
                        org.json.JSONObject(it.readBytes().toString(Charsets.UTF_8))
                    }
                    if (json.optBoolean("handoffRequested", false)) {
                        ru.bruce.dispatcherinbox.capture.CaptureSaveWorker.enqueue(
                            this@DispatcherApplication,
                            source,
                            json.getString("captureId"),
                        ).result.get()
                    }
                }
            }
        }
    }
}

class AppContainer(application: Application) {
    private val database = Room.databaseBuilder(
        application,
        InboxDatabase::class.java,
        "dispatcher-inbox.db",
    ).addMigrations(InboxDatabase.MIGRATION_1_3, InboxDatabase.MIGRATION_2_3, InboxDatabase.MIGRATION_3_4, InboxDatabase.MIGRATION_4_5).build()

    val dao: InboxDao = database.inboxDao()
    val settingsRepository = SettingsRepository(application)
    val attachmentStore = AttachmentStore(application)
    private val syncScheduler = SyncScheduler(application, settingsRepository)
    val inboxRepository = InboxRepository(
        dao = dao,
        attachmentStore = attachmentStore,
        factory = InboxItemFactory(),
        syncScheduler = syncScheduler,
    )
    private val driveAuth = DriveAuthorization(application)
    val syncItemProcessor = SyncItemProcessor(DriveGateway(
        ids = object : DriveIdStore {
            override suspend fun get(key: String) = dao.driveId(key)
            override suspend fun put(key: String, id: String) = dao.putDriveId(DriveCheckpoint(key, id))
        },
        tokenProvider = driveAuth::token,
        invalidateToken = driveAuth::clear,
        reportStatus = settingsRepository::setDriveStatus,
    ))
}
