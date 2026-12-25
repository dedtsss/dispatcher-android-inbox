package ru.bruce.dispatcherinbox

import android.app.Activity
import android.app.Instrumentation
import android.content.*
import android.graphics.Bitmap
import android.provider.MediaStore
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.bruce.dispatcherinbox.data.InboxStatus
import ru.bruce.dispatcherinbox.data.InboxType
import java.io.File

/**
 * Настоящий MainActivity, без тестовых часов Compose и прямых вызовов модели.
 * Подставляется только официальный ответ выбора файлов; все клики проходят через Android.
 */
@SdkSuppress(minSdkVersion=29)
class ControlledFilesDeviceTest {
    @get:Rule val empty:org.junit.rules.TestRule = EmulatorDraftFixture()
    @Test fun fourNativeUrisThroughActualResultThenRemoveReopenRecordAndCommit() = runBlocking<Unit> {
        val ins=InstrumentationRegistry.getInstrumentation()
        val ctx=ins.targetContext
        val pkg=ctx.packageName
        val app=(ctx.applicationContext as DispatcherApplication).container
        val old=app.settingsRepository.settings.first()
        check(old.driveAccount.isBlank())
        val device=UiDevice.getInstance(ins)
        val config=Configurator.getInstance()
        val oldTimeout=config.waitForIdleTimeout
        config.waitForIdleTimeout=150
        val dir=File(ctx.filesDir,"catching-ux-evidence").apply{mkdirs()}
        val trace=File(dir,"editor-native-steps.txt")
        trace.writeText("")
        fun note(s:String){trace.appendText(s+"\n")}
        fun text(s:String)=By.pkg(pkg).text(s)
        fun desc(s:String)=By.pkg(pkg).desc(s)
        fun visible(by:BySelector,ms:Long=13000):UiObject2 =
            checkNotNull(device.wait(Until.findObject(by),ms)){"Не видно: $by"}
        fun tap(by:BySelector) {
            repeat(3) {
                try {val b=visible(by).visibleBounds
                    if(b.width()>0 && b.height()>0 && device.click(b.centerX(),b.centerY()))return
                } catch (_:StaleObjectException) {}
            }
            error("Не удалось нажать видимую кнопку: $by")
        }
        fun tapScrolled(by:BySelector) {
            repeat(5) {
                val n=device.findObject(by)
                if (n!=null && runCatching {n.visibleBounds.height()>0}.getOrDefault(false)){tap(by);return}
                device.swipe(device.displayWidth/2,device.displayHeight*2/3,device.displayWidth/2,device.displayHeight/3,15)
            }
            tap(by)
        }
        suspend fun shot(name:String) {
            delay(320)
            val b=checkNotNull(ins.uiAutomation.takeScreenshot())
            try {File(dir,"editor-native-$name.png").outputStream().use{assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{b.recycle()}
            device.dumpWindowHierarchy(File(dir,"editor-native-$name.xml"))
        }
        val marker="cx"+System.currentTimeMillis()
        val uris=mutableListOf<android.net.Uri>()
        val names=(1..4).map{"$marker-$it.png"}
        val before=app.dao.observeAll().first().map{it.item.id}.toSet()
        val bitmap=Bitmap.createBitmap(72,72,Bitmap.Config.ARGB_8888)
        var monitor:Instrumentation.ActivityMonitor?=null
        fun reply(chosen:List<android.net.Uri>){
            monitor?.let(ins::removeMonitor)
            val clip=ClipData.newUri(ctx.contentResolver,"Тестовая подборка",chosen.first())
            chosen.drop(1).forEach{clip.addItem(ClipData.Item(it))}
            val intent=Intent().apply{clipData=clip;addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)}
            val filter=IntentFilter(Intent.ACTION_GET_CONTENT).apply{addDataType("*/*");addCategory(Intent.CATEGORY_OPENABLE)}
            monitor=ins.addMonitor(filter,Instrumentation.ActivityResult(Activity.RESULT_OK,intent),true)
        }
        val mic=desc("Начать запись").enabled(true)
        val stop=desc("Остановить и сохранить")
        try {
            app.settingsRepository.setDefaultOpenMode("voice")
            app.settingsRepository.setAutoSync(false)
            names.forEachIndexed{i,name->
                val u=ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply{
                    put(MediaStore.MediaColumns.DISPLAY_NAME,name);put(MediaStore.MediaColumns.MIME_TYPE,"image/png")
                    put(MediaStore.MediaColumns.RELATIVE_PATH,android.os.Environment.DIRECTORY_DOWNLOADS)
                })!!
                uris.add(u);bitmap.eraseColor(intArrayOf(0xFF5544AA.toInt(),0xFF008866.toInt(),0xFFCC8800.toInt(),0xFF3355BB.toInt())[i])
                ctx.contentResolver.openOutputStream(u)!!.use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
            }
            ActivityScenario.launch<MainActivity>(Intent(ctx,MainActivity::class.java)).use{scene->
                visible(mic)
                assertFalse(device.hasObject(By.pkg(pkg).textStartsWith("Вложения:")))
                reply(uris); tap(text("Файл"))
                visible(text("Вложения: 4"),45000)
                assertTrue(visible(mic).visibleBounds.height() >= 47 * ctx.resources.displayMetrics.density)
                assertTrue(checkNotNull(monitor).hits>0)
                note("0→4; кнопка Голос видна и активна");shot("4")
                tapScrolled(text("Все вложения (4)"));visible(text("Закрыть список"));shot("list")
                tapScrolled(desc("Убрать вложение 2: "+names[1]))
                visible(text("Вложения: 3"));tap(text("Закрыть список"))
                scene.recreate()
                visible(text("Вложения: 3"));visible(mic);note("После удаления второго и пересоздания осталось 3");shot("3")
                tap(mic);visible(stop);visible(text("Отменить запись"));shot("recording")
                delay(1200);tap(stop)
                val entry=withTimeout(60000){app.dao.observeAll().first{rs->rs.any{e->e.attachments.any{a->a.originalName==names[0]}}}.single{e->e.attachments.any{a->a.originalName==names[0]}}}
                assertEquals(InboxStatus.QUEUED,entry.item.status);assertEquals(InboxType.MIXED,entry.item.type)
                assertEquals(listOf(names[0],names[2],names[3]),entry.attachments.sortedBy{it.selectionIndex}.filter{it.mimeType=="image/png"}.map{it.originalName})
                val audio=entry.attachments.single{it.mimeType=="audio/mp4"}
                val data=File(audio.localPath).readBytes()
                assertTrue(data.size>8);assertEquals("ftyp",String(data,4,4,Charsets.US_ASCII))
                note("Одна локальная запись с изображениями 1,3,4 и M4A ${data.size} байт")
                visible(mic);reply(uris.take(2));tap(text("Файл"));visible(text("Вложения: 2"),45000)
                tap(desc("Добавить текст"));visible(desc("Поле текста"))
                scene.onActivity{it.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.window.decorView.windowToken,0)}
                delay(500)
                tapScrolled(desc("Убрать вложение 1: "+names[0]));visible(text("Вложения: 1"))
                tapScrolled(desc("Убрать вложение 1: "+names[1]))
                assertTrue(device.wait(Until.gone(By.pkg(pkg).textStartsWith("Вложения:")),15000))
                visible(desc("Поле текста"));visible(mic);note("2→1→0, поле текста открыто, микрофон доступен");shot("empty")
                tap(mic);visible(stop);visible(text("Отменить запись"));shot("cancel-button")
                tap(text("Отменить запись"));visible(mic)
                assertEquals(before+entry.item.id,app.dao.observeAll().first().map{it.item.id}.toSet())
                note("Отмена с экрана после нуля сработала; второго события нет");shot("canceled")
            }
        } catch(e:Throwable) {note("Остановилось: "+e.javaClass.simpleName+": "+e.message?.take(220));runCatching{shot("exception")};throw e}
        finally{
            // Не оставляем диктофон тестового эмулятора занятым, даже если упала последующая проверка.
            runCatching { if(device.hasObject(stop) && device.hasObject(text("Отменить запись"))) tap(text("Отменить запись")) }
            monitor?.let(ins::removeMonitor);bitmap.recycle();uris.forEach{ctx.contentResolver.delete(it,null,null)}
            app.settingsRepository.setDefaultOpenMode(old.defaultOpenMode)
            app.settingsRepository.setAutoSync(old.autoSync)
            config.waitForIdleTimeout=oldTimeout
        }
    }
}
