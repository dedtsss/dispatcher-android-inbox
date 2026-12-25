package ru.bruce.dispatcherinbox

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import java.io.File

/** Только для свежего офлайн-стенда. Не выбирает аккаунт, не обращается к провайдерам и
 * не включает очистку. Проверяем клики и хранилище, а не только наличие строк в коде. */
class SettingsReviewDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Test fun diagnosticsWifiEntryModesAndRoleHelp() = runBlocking<Unit> {
        check(Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = (context.applicationContext as DispatcherApplication).container.settingsRepository
        val original = repository.settings.first()
        check(original.driveAccount.isBlank())
        fun text(s: String) = compose.onNodeWithText(s).performScrollTo().assertIsDisplayed()
        fun click(s: String) = text(s).performClick()
        try {
            compose.onNodeWithText("Настройки").performClick()
            click("Google Drive")
            text("Аккаунт не выбран")
            click("Диагностика подключения")
            text("Скрыть диагностику подключения")
            text("Подключить Google Drive").assertIsEnabled()
            val out=File(context.filesDir,"catching-ux-evidence").apply { mkdirs() }
            val shot=instrumentation.uiAutomation.takeScreenshot()
            if (shot!=null) try {
                File(out,"editor-settings-drive.png").outputStream().use { assertTrue(shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)) }
            } finally { shot.recycle() }
            click("Скрыть диагностику подключения")
            click("Google Drive")
            click("Только по Wi-Fi")
            withTimeout(15000){repository.settings.first { it.wifiOnly != original.wifiOnly }}
            click("Только по Wi-Fi")
            withTimeout(15000){repository.settings.first { it.wifiOnly == original.wifiOnly }}
            text("Автосинхронизация").assertIsEnabled()
            compose.onNodeWithText("Локальные копии:",substring=true).performScrollTo().performClick()
            listOf("Не удалять","После подтверждённой загрузки","Через 7 дней после загрузки").forEach { text(it).assertIsEnabled() }
            compose.onNodeWithText("Локальные копии:",substring=true).performScrollTo().performClick()
            val one=compose.onAllNodesWithText("Текст")[0]
            one.performScrollTo().performClick()
            withTimeout(15000){repository.settings.first { it.defaultOpenMode == "text" }}
            val other=compose.onAllNodesWithText("Текст")[1]
            other.performScrollTo().performClick()
            withTimeout(15000){repository.settings.first { it.assistantOpenMode == "text" }}
            text("Сразу начинать запись").assertIsNotEnabled()
            compose.onAllNodesWithText("Голос")[1].performScrollTo().performClick()
            withTimeout(15000){repository.settings.first { it.assistantOpenMode == "voice" }}
            text("Сразу начинать запись").assertIsEnabled()
            text("Запросить роль ассистента").assertIsEnabled()
            text("Открыть выбор ассистента").assertIsEnabled()
            text("Открыть приложения по умолчанию").assertIsEnabled()
            if (Build.VERSION.SDK_INT < 33) text("Откройте шторку → «Изменить» → добавьте плитку «Catching».")
            else text("Добавить в шторку").assertIsEnabled()
        } finally {
            repository.setWifiOnly(original.wifiOnly)
            repository.setDefaultOpenMode(original.defaultOpenMode)
            repository.setAssistantOpenMode(original.assistantOpenMode)
        }
    }
}
