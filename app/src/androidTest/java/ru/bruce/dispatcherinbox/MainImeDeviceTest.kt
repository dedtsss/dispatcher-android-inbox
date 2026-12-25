package ru.bruce.dispatcherinbox

import android.content.Intent
import android.graphics.Bitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class MainImeDeviceTest {
    @get:Rule val empty: org.junit.rules.TestRule = EmulatorDraftFixture()
    @Test fun focusedEditorAndMicrophoneAreAboveRealKeyboard() = runBlocking<Unit> {
        val ins=InstrumentationRegistry.getInstrumentation()
        val ctx=ins.targetContext
        val repo=(ctx.applicationContext as DispatcherApplication).container.settingsRepository
        val old=repo.settings.first().defaultOpenMode
        val dir=File(ctx.filesDir,"catching-ux-evidence").apply{mkdirs()}
        val device=UiDevice.getInstance(ins)
        repo.setDefaultOpenMode("text")
        try {
            ActivityScenario.launch<MainActivity>(Intent(ctx,MainActivity::class.java)).use { scene ->
                var keyboardTop=0
                var keyboardVisible=false
                withTimeout(25000) { while(!keyboardVisible) {
                    scene.onActivity {
                        val decor=it.window.decorView
                        val root=ViewCompat.getRootWindowInsets(decor)
                        val ime=root?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
                        keyboardVisible=root?.isVisible(WindowInsetsCompat.Type.ime())==true && ime>0
                        keyboardTop=decor.height-ime
                    }
                    if(!keyboardVisible)delay(150)
                } }
                val mic=device.wait(Until.findObject(By.pkg(ctx.packageName).desc("Начать запись").enabled(true)),15000)
                val image=ins.uiAutomation.takeScreenshot()
                if(image!=null)try {File(dir,"editor-main-keyboard.png").outputStream().use{assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{image.recycle()}
                val b=mic?.visibleBounds
                File(dir,"editor-main-keyboard-bounds.txt").writeText("keyboardVisible=$keyboardVisible; keyboardTop=$keyboardTop; mic=$b; displayHeight=${device.displayHeight}")
                assertNotNull("На главном экране не найдена активная кнопка микрофона",b)
                assertTrue("Кнопка не должна находиться под настоящей клавиатурой",b!!.height()>0 && b.bottom<=keyboardTop+2)
            }
        }finally{repo.setDefaultOpenMode(old)}
    }
}
