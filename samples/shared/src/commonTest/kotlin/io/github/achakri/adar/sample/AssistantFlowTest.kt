package io.github.achakri.adar.sample

import io.github.achakri.adar.testing.ADARTestScope
import io.github.achakri.adar.testing.assertStableSerialNames
import io.github.achakri.adar.testing.runADARTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private fun assistant(services: SampleServices, test: suspend ADARTestScope.() -> Unit) =
    runADARTest({ sampleApp(services) }) {
        screen(SampleScreens.home).send(HomeEvent.OpenAssistant)
        awaitIdle()
        test()
    }

private fun ADARTestScope.ask(text: String): AssistantState {
    val screen = screen(SampleScreens.assistant)
    screen.send(AssistantEvent.Ask(text))
    awaitIdle()
    return screen.currentState
}

class AssistantFlowTest {
    private val signedIn = FakeAuth(signedIn = true)

    @Test
    fun eventsHaveStableNames() = assertStableSerialNames(AssistantEvent.serializer(), "assistant")

    @Test
    fun theModelLoadsTransactionsAndAnswers() = assistant(SampleServices(signedIn)) {
        val state = ask("show my transactions")
        assertEquals(2, state.transactions.size)
        assertEquals("Here are your latest transactions", state.reply)
        assertEquals(false, state.thinking)
    }

    @Test
    fun theModelCanOpenAnAccount() = assistant(SampleServices(signedIn)) {
        ask("take me to my savings")
        assertEquals("account", top().destination.id)
    }

    @Test
    fun withoutAnyModelTheKeywordRuleStillWorks() = assistant(SampleServices(signedIn, model = null)) {
        val state = ask("show my transactions")
        assertEquals(2, state.transactions.size)
        assertEquals(false, state.thinking)
        assertTrue(ask("take me to my savings").reply!!.startsWith("I could not do that"))
    }

    @Test
    fun anUnknownRequestIsExplained() = assistant(SampleServices(signedIn)) {
        assertTrue(ask("sing a song").reply!!.startsWith("I could not do that"))
    }
}
