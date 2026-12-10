package io.adar.runtime

import io.adar.capabilities.Capability
import io.adar.capabilities.CapabilityContext
import io.adar.capabilities.CapabilityDescriptor
import io.adar.contracts.AccessRequirement
import io.adar.contracts.CapabilityResult
import io.adar.contracts.SideEffect
import io.adar.contracts.invoke
import io.adar.state.StateTransition
import io.adar.testing.InMemoryRecorder
import io.adar.testing.runADARTest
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
