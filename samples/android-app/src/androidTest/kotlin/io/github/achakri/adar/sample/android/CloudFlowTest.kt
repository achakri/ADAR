package io.github.achakri.adar.sample.android

import android.content.Intent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetSocketAddress
import java.net.Socket

/** Needs `./gradlew :samples:backend-stub:run` on the development machine; skipped without it. */
@RunWith(AndroidJUnit4::class)
class CloudFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun present(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun waitForText(text: String) = compose.waitUntil(20_000) { present(text) }

    @Test
    fun aQuestionOnlyTheBackendUnderstandsIsAnswered() {
        val running = runCatching { Socket().use { it.connect(InetSocketAddress("10.0.2.2", 8787), 1_000) } }
        assumeTrue("backend stub is not running", running.isSuccess)
        val intent = Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
            .putExtra("cloudStub", true)
        ActivityScenario.launch<MainActivity>(intent).use {
            compose.waitUntil(20_000) { present("Sign in") || present("Assistant") }
            if (present("Sign in")) compose.onNodeWithText("Sign in").performClick()
            waitForText("Assistant")
            compose.onNodeWithText("Assistant").performClick()
            compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("question")).fetchSemanticsNodes().isNotEmpty() }
            // No keyword rule knows this phrase, so an answer can only have come from the backend.
            compose.onNodeWithTag("question").performTextInput("where did my money go")
            compose.onNodeWithTag("ask").performClick()
            waitForText("Coffee  -3.50 EUR")

            // Other tests expect to start signed out.
            it.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
            waitForText("Sign out")
            compose.onNodeWithText("Sign out").performClick()
            waitForText("Sign in")
        }
    }
}
