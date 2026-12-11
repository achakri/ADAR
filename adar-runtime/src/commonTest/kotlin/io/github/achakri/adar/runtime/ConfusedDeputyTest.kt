@file:OptIn(ADARExtensionApi::class)

package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ADARContext
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADARExtensionApi
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.EventClass
import io.github.achakri.adar.contracts.ExecutionResult
import io.github.achakri.adar.contracts.ExecutionStrategy
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.StrategyKind
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.state.StateTransition
import io.github.achakri.adar.testing.FakeCapability
import io.github.achakri.adar.testing.runADARTest
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val Restricted = DestinationKey("restricted", Unit.serializer())

/** An event a model may send must not lend it the application's authority. */
class ConfusedDeputyTest {
    private val emitting = object : ExecutionStrategy {
        override val kind = StrategyKind.LOCAL_AGENT

        override suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult =
            ExecutionResult.Proposal(
                listOf(
                    ADARCommand.EmitScreenEvent(
                        context.screen!!.instanceId, "list.loaded",
                        ADARProtocol.json.parseToJsonElement("""{"value":"x"}"""),
                    ),
                ),
                null,
            )
    }

    private val hidden = FakeCapability(
        CapabilityDescriptor(Fetch, "fetch", SideEffect.READ_ONLY, AccessRequirement.None),
    ) { query: String, _ -> CapabilityResult.Success(query) }

    private val screen = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
        initialState { ListState() }
        reducer { state, event ->
            when (event) {
                // The application's own reaction to this event is powerful.
                is ListEvent.Loaded -> StateTransition(
                    state.copy(result = event.value),
                    commands = listOf(
                        Fetch.command("secret"),
                        ADARCommand.Navigate(NavigationRequest.Push(Restricted())),
                    ),
                )
                else -> StateTransition(state)
            }
        }
        classify { if (it is ListEvent.Add) EventClass.Intent() else EventClass.Deterministic }
        agentEvents(ListEvent.Loaded.serializer())
    }

    @Test
    fun commandsCausedByAnEmittedEventKeepTheModelsLimits() = runADARTest({
        startDestination = Home()
        registerScreen(screen)
        registerScreen(listScreen(Restricted))
        registerCapability(hidden)
        strategies { listOf(emitting) }
    }) {
        val home = screen(screen)
        home.send(ListEvent.Add(1))
        awaitIdle()
        assertEquals("x", home.currentState.result)
        assertTrue(hidden.invocations.isEmpty(), "a hidden capability ran")
        assertEquals("home", top().destination.id, "a screen closed to models was opened")
    }
}
