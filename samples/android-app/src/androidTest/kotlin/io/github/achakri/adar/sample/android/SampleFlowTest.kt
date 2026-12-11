package io.github.achakri.adar.sample.android

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SampleFlowTest {
    @get:Rule
    // v2 queues UI work. The older rule resumes it on whatever thread published the state, and the runtime
    // publishes from background threads, so composition would run on two threads at once.
    val compose = createAndroidComposeRule<MainActivity>()

    private fun waitForTag(tag: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun back() = compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    private fun ask(question: String) {
        compose.onNodeWithTag("question").performTextClearance()
        compose.onNodeWithTag("question").performTextInput(question)
        compose.onNodeWithTag("ask").performClick()
    }

    @Test
    fun signInBrowsePayAskAndSignOut() {
        waitForText("Sign in")
        compose.onNodeWithText("Sign in").performClick()

        waitForTag("account-acc-1")
        compose.onNodeWithTag("account-acc-1").performClick()
        waitForText("1250.50 EUR")
        compose.onNodeWithText("Refresh").performClick()
        waitForText("1250.51 EUR")
        compose.onNodeWithTag("balance").assertTextEquals("1250.51 EUR")
        // The third entry arrives only if the stream keeps delivering.
        waitForText("Direct debit")

        back()
        waitForTag("account-acc-1")
        compose.onNodeWithTag("loading").assertDoesNotExist()
        compose.onNodeWithTag("account-acc-error").performClick()
        waitForTag("error")
        back()

        // Declining the confirmation sends nothing; confirming sends the payment.
        waitForText("New payment")
        compose.onNodeWithText("New payment").performClick()
        waitForTag("amount")
        compose.onNodeWithTag("amount").performTextInput("12.50")
        compose.onNodeWithTag("pay").performClick()
        waitForText("Pay 12.50 EUR")
        compose.onNodeWithText("Cancel").performClick()
        waitForText("Payment not sent")
        compose.onNodeWithTag("pay").performClick()
        waitForText("Pay 12.50 EUR")
        compose.onNodeWithText("Confirm").performClick()
        waitForText("Payment sent")
        back()

        // The assistant: a proposal that loads data, one that navigates, and one it cannot handle.
        waitForText("Assistant")
        compose.onNodeWithText("Assistant").performClick()
        waitForTag("question")
        ask("show my transactions")
        waitForText("Here are your latest transactions")
        waitForText("Coffee  -3.50 EUR")
        ask("open savings")
        waitForText("Savings")
        back()
        waitForTag("question")
        ask("sing a song")
        waitForText("I could not do that. Try \"show my transactions\".")
        back()

        waitForText("Sign out")
        compose.onNodeWithText("Sign out").performClick()
        waitForText("Sign in")
    }
}
