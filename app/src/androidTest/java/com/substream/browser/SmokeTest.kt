package com.substream.browser

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

/**
 * AI-NOTE: Instrumented smoke test (needs an emulator/phone; run `scripts/smoke_test.sh`).
 * Opens every bottom tab and the Settings hub categories. Would have caught the v1.1.0 Player-tab VerifyError crash
 * (a crash fails the test automatically). Add new top-level screens here.
 */
class SmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun openTab(label: String) {
        rule.onNodeWithText(label).performClick()
        rule.waitForIdle()
    }

    @Test fun everyBottomTabOpensWithoutCrash() {
        for (tab in listOf("Player", "Library", "Settings", "Browser")) openTab(tab)
    }

    @Test fun settingsHubShowsCategoriesAndOpensOne() {
        openTab("Settings")
        rule.onNodeWithText("Subtitles & Translation").assertIsDisplayed()
        rule.onNodeWithText("Subtitles & Translation").performClick()
        rule.waitForIdle()
    }
}
