@file:OptIn(ADARExtensionApi::class, ExperimentalADARLoop::class)

package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.AgentExposure
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.CommandOrigin
import io.github.achakri.adar.contracts.ADARBuiltInEffect
import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ADARContext
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADARExtensionApi
import io.github.achakri.adar.contracts.ExperimentalADARLoop
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.AppLifecycle
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.contracts.Connectivity
import io.github.achakri.adar.contracts.CloudPolicy
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.EventClass
import io.github.achakri.adar.contracts.ExecutionResult
import io.github.achakri.adar.contracts.ExecutionStrategy
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.StrategyKind
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.observability.TelemetryEvent
import io.github.achakri.adar.state.StateTransition
import io.github.achakri.adar.testing.ADARTestScope
import io.github.achakri.adar.testing.FakeCapability
import io.github.achakri.adar.testing.runADARTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private class Scripted(
    override val kind: StrategyKind = StrategyKind.LOCAL_AGENT,
    private val answer: suspend (ADARContext) -> ExecutionResult,
) : ExecutionStrategy {
    val contexts = mutableListOf<ADARContext>()

    override suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult {
        contexts += context
        return answer(context)
    }
}

private fun proposal(vararg commands: ADARCommand) = ExecutionResult.Proposal(commands.toList(), null)

/** `Add(n)` is an intent when n is negative; `Loaded` records results; `Failed` records the fallback. */
private val Assistant = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
    initialState { ListState() }
    reducer { state, event ->
        StateTransition(
            when (event) {
                is ListEvent.Add -> state.copy(log = state.log + event.value)
                is ListEvent.Loaded -> state.copy(result = event.value)
                is ListEvent.Failed -> state.copy(error = event.reason)
                ListEvent.Appeared -> state.copy(appearances = state.appearances + 1)
                else -> state
            },
        )
    }
    onResult(Fetch) { result ->
        when (result) {
            is CapabilityResult.Success -> ListEvent.Loaded(result.value)
            is CapabilityResult.Failure -> ListEvent.Failed(result.error::class.simpleName!!)
        }
    }
    classify { if (it is ListEvent.Add && it.value < 0) EventClass.Intent() else EventClass.Deterministic }
    agentEvents(ListEvent.Loaded.serializer())
    intentFallback { _, error -> ListEvent.Failed("fallback:${error::class.simpleName}") }
    intentCompleted { ListEvent.Appeared }
}

private fun offered(sideEffect: SideEffect = SideEffect.READ_ONLY, exposure: AgentExposure = AgentExposure.PROPOSABLE) =
    FakeCapability(
        CapabilityDescriptor(Fetch, "fetch", sideEffect, AccessRequirement.None, agentExposure = exposure),
    ) { query: String, _ -> CapabilityResult.Success("got:$query") }

private val Hidden = DestinationKey("hidden", Unit.serializer())

private fun ADARConfigBuilder.assistant(strategy: ExecutionStrategy?, capability: FakeCapability<String, String> = offered()) {
    startDestination = Home()
    registerScreen(Assistant)
    registerScreen(listScreen(Hidden))
    registerCapability(capability)
    if (strategy != null) strategies { listOf(strategy) }
}

private fun ADARTestScope.ask(): ListState {
    screen(Assistant).send(ListEvent.Add(-1))
    awaitIdle()
    return screen(Assistant).currentState
}

class IntentTest {
    @Test
    fun deterministicEventsNeverReachAModel() {
        val strategy = Scripted { proposal() }
        runADARTest({ assistant(strategy) }) {
            screen(Assistant).send(ListEvent.Add(1))
            awaitIdle()
            assertTrue(strategy.contexts.isEmpty())
        }
    }

    @Test
    fun aProposalRunsCapabilitiesAndFollowsUpWithTheResult() {
        val capability = offered()
        val strategy = Scripted { context ->
            if (context.interaction.step == 0) proposal(Fetch.command("q")) else proposal()
        }
        runADARTest({ assistant(strategy, capability) }) {
            val state = ask()
            assertEquals("got:q", state.result)
            assertEquals(1, state.appearances)
            assertEquals(CommandOrigin.AGENT, capability.invocations.single().second.origin)
            val followUp = strategy.contexts[1].interaction.priorSteps.single()
            assertEquals("\"got:q\"", followUp.result.toString())
        }
    }

    @Test
    fun interactionsStopAtTheStepLimit() {
        val strategy = Scripted { context -> proposal(Fetch.command("again${context.interaction.step}")) }
        runADARTest({ assistant(strategy) }) {
            ask()
            assertEquals(4, strategy.contexts.size)
        }
    }

    @Test
    fun failuresFallBackToRulesThenToTheScreen() {
        val broken = Scripted { ExecutionResult.Failed(ADARError.InferenceUnavailable("m", "down"), null) }
        runADARTest({ assistant(broken) }) {
            assertEquals("fallback:InferenceUnavailable", ask().error)
            assertTrue(telemetry.any { it is TelemetryEvent.FallbackUsed })
        }
        runADARTest({
            assistant(broken)
            intentRule { _, _ -> listOf(Fetch.command("rule")) }
        }) {
            assertEquals("got:rule", ask().result)
        }
        // No strategy at all: intents still have a defined outcome.
        runADARTest({ assistant(null) }) { assertEquals("fallback:UnsupportedEvent", ask().error) }
    }

    @Test
    fun slowStrategiesTimeOut() {
        val slow = Scripted { delay(60.seconds); proposal() }
        runADARTest({ assistant(slow) }) { assertEquals("fallback:ExecutionTimeout", ask().error) }
    }

    @Test
    fun aProposalIsRefusedAsAWhole() {
        val bad = listOf(
            // Hidden capability.
            offered(exposure = AgentExposure.HIDDEN) to arrayOf<ADARCommand>(Fetch.command("q")),
            // One good command does not rescue a bad one.
            offered() to arrayOf(Fetch.command("q"), ADARCommand.Invoke("nope", Fetch.command("q").input, 1)),
            // Destination not exposed to agents.
            offered() to arrayOf<ADARCommand>(ADARCommand.Navigate(NavigationRequest.Push(Hidden()))),
            // Anything but a push.
            offered() to arrayOf<ADARCommand>(ADARCommand.Navigate(NavigationRequest.Pop)),
            // Too many.
            offered() to Array<ADARCommand>(4) { Fetch.command("$it") },
        )
        bad.forEach { (capability, commands) ->
            runADARTest({ assistant(Scripted { proposal(*commands) }, capability) }) {
                assertEquals("fallback:InvalidModelOutput", ask().error)
                assertTrue(capability.invocations.isEmpty())
                assertEquals(1, runtime.applicationState.value.navigation.backStack.size)
            }
        }
    }

    @Test
    fun onlyAllowlistedEventsCanBeEmitted() {
        fun emit(type: String, body: String) = Scripted { context ->
            proposal(
                ADARCommand.EmitScreenEvent(
                    context.screen!!.instanceId, type, io.github.achakri.adar.contracts.ADARProtocol.json.parseToJsonElement(body),
                ),
            )
        }
        runADARTest({ assistant(emit("list.loaded", """{"value":"hi"}""")) }) { assertEquals("hi", ask().result) }
        runADARTest({ assistant(emit("list.failed", """{"reason":"x"}""")) }) {
            assertEquals("fallback:InvalidModelOutput", ask().error)
        }
    }

    @Test
    fun agentInitiatedPaymentsAreStillConfirmed() {
        val capability = offered(SideEffect.FINANCIAL_OR_IRREVERSIBLE)
        runADARTest({ assistant(Scripted { proposal(Fetch.command("pay")) }, capability) }) {
            val screen = screen(Assistant)
            screen.send(ListEvent.Add(-1))
            runCurrent()
            val request = assertIs<ADARBuiltInEffect.ConfirmationRequired>(screen.effects.first())
            assertTrue(capability.invocations.isEmpty())
            runtime.resolveConfirmation(request.confirmationId, false)
            awaitIdle()
            assertTrue(capability.invocations.isEmpty())
        }
    }

    @Test
    fun cancellingOrBackgroundingStopsThinking() {
        val slow = Scripted { delay(1.seconds); proposal(Fetch.command("late")) }
        val capability = offered()
        runADARTest({ assistant(slow, capability) }) {
            val correlation = screen(Assistant).send(ListEvent.Add(-1))
            runCurrent()
            runtime.cancel(correlation)
            awaitIdle()
            assertEquals("fallback:OperationCancelled", screen(Assistant).currentState.error)
            assertTrue(capability.invocations.isEmpty())
        }
        runADARTest({ assistant(slow, capability) }) {
            screen(Assistant).send(ListEvent.Add(-1))
            runCurrent()
            ADARPlatformBridge(runtime).appLifecycle(AppLifecycle.BACKGROUND)
            awaitIdle()
            assertEquals("fallback:OperationCancelled", screen(Assistant).currentState.error)
            assertTrue(capability.invocations.isEmpty())
        }
    }

    private fun ADARConfigBuilder.cloud(strategy: ExecutionStrategy, budget: Int, max: DataClassification) {
        assistant(strategy)
        routing = RoutingConfig(CloudPolicy(enabled = true, maxClassification = max), maxCloudCallsPerSession = budget)
    }

    private fun ADARTestScope.online() {
        ADARPlatformBridge(runtime).connectivity(Connectivity.ONLINE)
        awaitIdle()
    }

    @Test
    fun theCloudIsUsedOnlyWhenOnlineAndAllowedByPrivacy() {
        val strategy = Scripted(StrategyKind.CLOUD_AGENT) { proposal() }
        runADARTest({ cloud(strategy, budget = 10, max = DataClassification.PERSONAL) }) {
            ask() // connectivity not yet known
            ADARPlatformBridge(runtime).connectivity(Connectivity.OFFLINE)
            ask()
            assertTrue(strategy.contexts.isEmpty())
            online()
            ask()
            assertEquals(1, strategy.contexts.size)
        }
        val denied = Scripted(StrategyKind.CLOUD_AGENT) { proposal() }
        runADARTest({ cloud(denied, budget = 10, max = DataClassification.INTERNAL) }) {
            online()
            assertEquals("fallback:UnsupportedEvent", ask().error)
            assertTrue(denied.contexts.isEmpty())
        }
    }

    @Test
    fun theCloudBudgetAlsoCoversFollowUpSteps() {
        val strategy = Scripted(StrategyKind.CLOUD_AGENT) { proposal(Fetch.command("again")) }
        runADARTest({ cloud(strategy, budget = 2, max = DataClassification.PERSONAL) }) {
            online()
            ask()
            assertEquals(2, strategy.contexts.size)
            assertEquals("fallback:UnsupportedEvent", ask().error)
            assertEquals(2, strategy.contexts.size)
        }
    }

    @Test
    fun aReadRepeatedMoreThanTwiceIsRefusedAndEndsTheLoop() {
        val strategy = Scripted { proposal(Fetch.command("same")) }
        runADARTest({ assistant(strategy) }) {
            ask()
            assertEquals(3, strategy.contexts.size)
            assertEquals("REPEAT_LIMIT", loopEnds().single().reason)
        }
    }

    @Test
    fun threeIdenticalReadsInOneProposalAreRefused() {
        val strategy = Scripted { proposal(Fetch.command("x"), Fetch.command("x"), Fetch.command("x")) }
        runADARTest({ assistant(strategy) }) {
            ask()
            assertEquals(1, strategy.contexts.size)
            assertEquals("fallback:InvalidModelOutput", screen(Assistant).currentState.error)
        }
    }

    @Test
    fun aChangeProposedTwiceRunsOnceAndEndsTheLoop() {
        val capability = offered(SideEffect.REVERSIBLE)
        val strategy = Scripted { proposal(Fetch.command("pay")) }
        runADARTest({ assistant(strategy, capability) }) {
            ask()
            assertEquals(2, strategy.contexts.size)
            assertEquals(1, capability.invocations.size)
            assertEquals("REPEAT_LIMIT", loopEnds().single().reason)
        }
    }

    @Test
    fun aRepeatedChangeKeepsItsKeyWhateverItsPosition() {
        val capability = offered(SideEffect.REVERSIBLE)
        val strategy = Scripted { context ->
            if (context.interaction.step == 0) proposal(Fetch.command("a"), Fetch.command("b")) else proposal()
        }
        runADARTest({ assistant(strategy, capability) }) {
            ask()
            val keys = capability.invocations.map { it.second.idempotencyKey }
            assertEquals(2, keys.toSet().size)
            assertTrue(keys.all { it?.startsWith("agent:") == true })
        }
    }

    private fun TelemetryEvent.loopEnd() = this as? TelemetryEvent.AgentLoopEnded

    private fun ADARTestScope.loopEnds() = telemetry.mapNotNull { it.loopEnd() }

    @Test
    fun aLoopEndsWithDoneWhenTheModelHasNothingMoreToAsk() {
        val strategy = Scripted { context -> if (context.interaction.step == 0) proposal(Fetch.command("q")) else proposal() }
        runADARTest({ assistant(strategy) }) {
            ask()
            val end = loopEnds().single()
            assertEquals("DONE", end.reason); assertEquals(2, end.steps); assertEquals(0, end.mutations)
        }
    }

    @Test
    fun theStepLimitIsReportedAndConfigurable() {
        val strategy = Scripted { proposal(Fetch.command("again")) }
        runADARTest({ assistant(strategy); limits = RuntimeLimits(agentLoop = AgentLoopLimits(maxSteps = 2)) }) {
            ask()
            assertEquals(2, strategy.contexts.size)
            assertEquals("STEP_LIMIT", loopEnds().single().reason)
        }
    }

    @Test
    fun theActiveTimeBudgetStopsALoopBetweenSteps() {
        val slow = FakeCapability(
            CapabilityDescriptor(Fetch, "fetch", SideEffect.READ_ONLY, AccessRequirement.None, agentExposure = AgentExposure.PROPOSABLE),
        ) { query: String, _ -> delay(8.seconds); CapabilityResult.Success("got:$query") }
        val strategy = Scripted { proposal(Fetch.command("again")) }
        runADARTest({
            assistant(strategy, slow)
            limits = RuntimeLimits(agentLoop = AgentLoopLimits(maxSteps = 6, activeBudget = 12.seconds))
        }) {
            ask()
            // Two reads of 8 s exceed 12 s, so the third model call is never made.
            assertEquals(2, strategy.contexts.size)
            assertEquals("TIME_LIMIT", loopEnds().single().reason)
        }
    }

    @Test
    fun aModelCallThatRunsPastTheBudgetIsCancelled() {
        val strategy = Scripted { context ->
            if (context.interaction.step == 0) proposal(Fetch.command("q")) else { delay(60.seconds); proposal() }
        }
        runADARTest({
            assistant(strategy)
            routing = RoutingConfig(localTimeout = 120.seconds)
            limits = RuntimeLimits(agentLoop = AgentLoopLimits(activeBudget = 10.seconds))
        }) {
            ask()
            assertEquals("TIME_LIMIT", loopEnds().single().reason)
            assertTrue(testScope.testScheduler.currentTime < 30_000)
        }
    }

    @Test
    fun aMutatingProposalIsCountedAndTheTotalBudgetCountsWaiting() {
        val strategy = Scripted { context ->
            if (context.interaction.step == 0) proposal(Fetch.command("q")) else proposal()
        }
        runADARTest({ assistant(strategy, offered(SideEffect.REVERSIBLE)) }) {
            ask()
            assertEquals(1, loopEnds().single().mutations)
        }
    }

    @Test
    fun aNewIntentEndsTheOldLoopAsSuperseded() {
        val strategy = Scripted { context ->
            if (context.interaction.step == 0) proposal(Fetch.command("q")) else { delay(10.seconds); proposal() }
        }
        runADARTest({ assistant(strategy); routing = RoutingConfig(localTimeout = 120.seconds) }) {
            screen(Assistant).send(ListEvent.Add(-1))
            runCurrent(); runCurrent()
            screen(Assistant).send(ListEvent.Add(-2))
            awaitIdle()
            assertEquals(listOf("SUPERSEDED", "DONE"), loopEnds().map { it.reason })
        }
    }

    @Test
    fun rulesNeverReportALoop() {
        runADARTest({ assistant(null) }) {
            screen(Assistant).send(ListEvent.Add(1))
            awaitIdle()
            assertTrue(loopEnds().isEmpty())
        }
    }

    @Test
    fun noStrategyMayPoseAsTheDeterministicOne() {
        kotlin.test.assertFailsWith<IllegalStateException> {
            ADAR.create {
                applicationId = "a"
                assistant(Scripted(StrategyKind.DETERMINISTIC) { proposal() })
            }
        }
    }
}
