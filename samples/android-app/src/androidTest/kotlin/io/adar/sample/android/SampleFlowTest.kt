package io.adar.sample.android

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SampleFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun waitForTag(tag: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun browseRefreshAndGoBack() {
        waitForTag("account-acc-1")
        compose.onNodeWithTag("account-acc-1").performClick()

        waitForText("1250.50 EUR")
        compose.onNodeWithText("Refresh").performClick()
        waitForText("1250.51 EUR")
        compose.onNodeWithTag("balance").assertTextEquals("1250.51 EUR")

        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForTag("account-acc-1")
        compose.onNodeWithTag("loading").assertDoesNotExist()

        // The failing account shows its error state.
        compose.onNodeWithTag("account-acc-error").performClick()
        waitForTag("error")
    }
}
