package com.pocketagent.app

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** v1.3.4: the app starts and draws its first screen (onboarding or home) without crashing. */
@RunWith(AndroidJUnit4::class)
class AppLaunchTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun firstScreenIsShown() {
        rule.waitForIdle()
        rule.onRoot().assertIsDisplayed()
    }

    @Test fun approvalQueueStartsEmpty() {
        rule.waitForIdle()
        assert(PocketAgentApp.instance.agent.confirmQueue.value.isEmpty())
    }
}
