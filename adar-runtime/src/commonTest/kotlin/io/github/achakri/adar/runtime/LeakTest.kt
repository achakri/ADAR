package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.Capability
import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.state.StateTransition
import io.github.achakri.adar.testing.InMemoryRecorder
import io.github.achakri.adar.testing.runADARTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A user's words must not travel out through error messages or command keys. */
class LeakTest {
    private val chatty = object : Capability<String, String> {
        override val descriptor =
            CapabilityDescriptor(Fetch, "fetch", SideEffect.READ_ONLY, AccessRequirement.None)

        override fun validate(input: String) = listOf("'$input' is not allowed")

        override suspend fun execute(input: String, context: CapabilityContext) = CapabilityResult.Success(input)
    }

    private val screen = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
        initialState { ListState() }
        reducer { state, event ->
            StateTransition(
                state,
                commands = if (event is ListEvent.Add) listOf(Fetch.command("jane@example.org")) else emptyList(),
            )
        }
    }

    @Test
    fun validationMessagesStayOutOfTelemetryAndRecordings() {
        val recorder = InMemoryRecorder()
        runADARTest({
            startDestination = Home()
            registerScreen(screen)
            registerCapability(chatty)
            recorder(recorder)
        }) {
            screen(screen).send(ListEvent.Add(1))
            awaitIdle()
            assertTrue(telemetry.any { "SchemaValidationFailed" in it.toString() })
            assertFalse(telemetry.any { "jane@" in it.toString() })
            assertFalse("jane@" in recorder.entries.toString())
        }
    }
}
