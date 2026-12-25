package ru.bruce.dispatcherinbox

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class TabTransitionTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun settingsDoNotRestoreUnsavedCredentialDraft() {
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Google Drive").performScrollTo().assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("synthetic-local-draft")
        val saveKey = "Сохранить ключ на устройстве"
        compose.onNodeWithText(saveKey).performScrollTo().assertIsEnabled()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText(saveKey).performScrollTo().assertIsNotEnabled()
    }

    @Test fun ordinaryTabsAndBackCompleteWithoutFade() {
        val capture = "Начать запись"
        fun selector(label: String) = if (label == capture) hasContentDescription(label) else hasText(label)
        val queue = "Очередь доставки"
        val settings = "Версия и обновления"
        compose.onNode(selector(capture)).assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        val journal = StringBuilder("Источник: Compose test clock, не wall-clock производительность телефона.\n")
        fun settled(target: String, outgoing: String) {
            var frames = 0
            do {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                frames++
            } while (frames < 6 && compose.onAllNodes(selector(outgoing)).fetchSemanticsNodes().isNotEmpty())
            compose.onNode(selector(target)).assertIsDisplayed()
            compose.onNode(selector(outgoing)).assertDoesNotExist()
            journal.append("$outgoing → $target: $frames кадров, не более 96 мс тестового времени\n")
        }
        repeat(3) {
            compose.onNodeWithText("Настройки").performClick()
            settled(settings, capture)
            compose.onNodeWithText("Очередь").performClick()
            settled(queue, settings)
            compose.onNodeWithText("Записать").performClick()
            settled(capture, queue)
        }
        compose.onNodeWithText("Настройки").performClick()
        settled(settings, capture)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        settled(capture, settings)
        compose.onNodeWithText("Записать").performClick()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.onNode(selector(capture)).assertIsDisplayed()
        journal.append("Повтор Capture: тот же экран; 2 кадра тестовых часов\n")
        val context = compose.activity
        val dir = java.io.File(context.getExternalFilesDir(null), "catching-evidence").apply { mkdirs() }
        java.io.File(dir, "meter-navigation.txt").writeText(journal.toString())
        compose.mainClock.autoAdvance = true
    }
}
