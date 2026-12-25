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
        // До открытия экранов и старта рабочего потока переносим только прежние отмеченные журналы.
        ru.bruce.dispatcherinbox.capture.CaptureOutbox.sources.forEach { source ->
            runCatching { ru.bruce.dispatcherinbox.capture.CaptureOutbox.importLegacy(this, source) }
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            // Восстановление сохранения не зависит от доступности Drive и очереди отправки.
            ru.bruce.dispatcherinbox.capture.CaptureSaveWorker.recover(this@DispatcherApplication)
            container.syncScheduler.repair()
        }
    }
}

class AppContainer(application: Application) {
    private val database = Room.databaseBuilder(
        application,
        InboxDatabase::class.java,
        "dispatcher-inbox.db",
    ).addMigrations(
        InboxDatabase.MIGRATION_1_3, InboxDatabase.MIGRATION_2_3, InboxDatabase.MIGRATION_3_4,
        InboxDatabase.MIGRATION_4_5, InboxDatabase.MIGRATION_5_6,
    ).build()

    val dao: InboxDao = database.inboxDao()
    val settingsRepository = SettingsRepository(application)
    val attachmentStore = AttachmentStore(application)
    val syncScheduler = SyncScheduler(application, settingsRepository)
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
