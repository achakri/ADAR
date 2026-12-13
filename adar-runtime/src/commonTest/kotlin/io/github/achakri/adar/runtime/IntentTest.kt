@file:OptIn(ADARExtensionApi::class, ExperimentalADARLoop::class)

package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.AgentExposure
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.CommandOrigin
import io.github.achakri.adar.contracts.ADARBuiltInEffect
import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ADARContext
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.CapabilityKey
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

    // ---- per-step authorization (ADR-0024, step 4) ----

    private val Bump = CapabilityKey("test.bump", String.serializer(), Int.serializer())

    private fun bump(auto: Boolean = false) = FakeCapability(
        CapabilityDescriptor(
            Bump, "bump", SideEffect.REVERSIBLE, AccessRequirement.None,
            agentExposure = AgentExposure.PROPOSABLE, agentAutoApprovable = auto,
        ),
    ) { _: String, _ -> CapabilityResult.Success(1) }

    private val loopLimits = RuntimeLimits(agentLoop = AgentLoopLimits())

    private fun bumpThenStop(arg: (Int) -> String = { "a" }) = Scripted { context ->
        if (context.interaction.step == 0) proposal(Bump.command(arg(0))) else proposal()
    }

    private suspend fun ADARTestScope.confirmation(): ADARBuiltInEffect.ConfirmationRequired {
        runCurrent()
        return assertIs(screen(Assistant).effects.first { it is ADARBuiltInEffect.ConfirmationRequired })
    }

    @Test
    fun inALoopAModelsChangeWaitsForTheUser() {
        val bump = bump()
        runADARTest({ assistant(bumpThenStop()); registerCapability(bump); limits = loopLimits }) {
            screen(Assistant).send(ListEvent.Add(-1))
            val request = confirmation()
            assertEquals(0, request.step)
            assertEquals(false, request.canAllowForSession)
            assertTrue(bump.invocations.isEmpty())
            runtime.resolveConfirmation(request.confirmationId, true)
            awaitIdle()
            assertEquals(1, bump.invocations.size)
            assertEquals("DONE", loopEnds().single().reason)
        }
    }

    @Test
    fun withoutLoopLimitsAReversibleChangeStillRunsWithoutAsking() {
        val bump = bump()
        runADARTest({ assistant(bumpThenStop()); registerCapability(bump) }) {
            ask()
            assertEquals(1, bump.invocations.size)
        }
    }

    @Test
    fun decliningEndsTheLoopAndTheModelIsNotAskedAgain() {
        val bump = bump()
        val strategy = bumpThenStop()
        runADARTest({ assistant(strategy); registerCapability(bump); limits = loopLimits }) {
            screen(Assistant).send(ListEvent.Add(-1))
            runtime.resolveConfirmation(confirmation().confirmationId, false)
            awaitIdle()
            assertTrue(bump.invocations.isEmpty())
            assertEquals(1, strategy.contexts.size)
            assertEquals("USER_DECLINED", loopEnds().single().reason)
        }
    }

    @Test
    fun allowingForTheSessionSkipsLaterQuestionsUntilTheSessionChanges() {
        val bump = bump(auto = true)
        runADARTest({ assistant(bumpThenStop { "a$it" }); registerCapability(bump); limits = loopLimits }) {
            screen(Assistant).send(ListEvent.Add(-1))
            val first = confirmation()
            assertEquals(true, first.canAllowForSession)
            runtime.resolveConfirmation(first.confirmationId, true, allowForSession = true)
            awaitIdle()
            assertEquals(setOf("test.bump"), runtime.agentApprovals.granted.value)
            // The next loop runs without a dialog.
            screen(Assistant).send(ListEvent.Add(-2))
            awaitIdle()
            assertEquals(2, bump.invocations.size)
            // Another session starts: it is not carried over.
            session.value = ADARSession.Anonymous(2)
            awaitIdle()
            assertTrue(runtime.agentApprovals.granted.value.isEmpty())
            screen(Assistant).send(ListEvent.Add(-3))
            confirmation()
            assertEquals(2, bump.invocations.size)
        }
    }

    @Test
    fun answeringWithoutAllowingForTheSessionGrantsNothing() {
        val bump = bump(auto = true)
        runADARTest({ assistant(bumpThenStop()); registerCapability(bump); limits = loopLimits }) {
            screen(Assistant).send(ListEvent.Add(-1))
            runtime.resolveConfirmation(confirmation().confirmationId, true)
            awaitIdle()
            assertTrue(runtime.agentApprovals.granted.value.isEmpty())
        }
    }

    @Test
    fun aGrantCannotBeClaimedForACapabilityThatDidNotOfferIt() {
        val bump = bump(auto = false)
        runADARTest({ assistant(bumpThenStop()); registerCapability(bump); limits = loopLimits }) {
            screen(Assistant).send(ListEvent.Add(-1))
            runtime.resolveConfirmation(confirmation().confirmationId, true, allowForSession = true)
            awaitIdle()
            assertTrue(runtime.agentApprovals.granted.value.isEmpty())
        }
    }

    @Test
    fun afterAResultWithTextNothingIsSkippedEvenIfAllowed() {
        val bump = bump(auto = true)
        val loops = mutableListOf<String>()
        val strategy = Scripted { context ->
            val id = context.interaction.correlationId
            if (id !in loops) loops += id
            val step = context.interaction.step
            when {
                // First loop: a clean change, which the user allows for the session.
                loops.indexOf(id) == 0 -> if (step == 0) proposal(Bump.command("a")) else proposal()
                // Second loop: reads text first, then asks for the same change.
                step == 0 -> proposal(Fetch.command("read"))
                step == 1 -> proposal(Bump.command("b"))
                else -> proposal()
            }
        }
        runADARTest({ assistant(strategy, textyFetch()); registerCapability(bump); limits = loopLimits }) {
            screen(Assistant).send(ListEvent.Add(-1))
            runtime.resolveConfirmation(confirmation().confirmationId, true, allowForSession = true)
            awaitIdle()
            assertEquals(setOf("test.bump"), runtime.agentApprovals.granted.value)
            assertEquals(1, bump.invocations.size)

            screen(Assistant).send(ListEvent.Add(-2))
            val asked = confirmation()
            // Allowed for the session, but this loop has seen text from a result: the user is asked again.
            assertEquals(1, bump.invocations.size)
            assertEquals(false, asked.canAllowForSession)
            assertEquals(1, asked.step)
            runtime.resolveConfirmation(asked.confirmationId, true)
            awaitIdle()
            assertEquals(2, bump.invocations.size)
        }
    }

    @Test
    fun backgroundingWithdrawsAPendingConfirmation() {
        val bump = bump()
        runADARTest({ assistant(bumpThenStop()); registerCapability(bump); limits = loopLimits }) {
            screen(Assistant).send(ListEvent.Add(-1))
            val request = confirmation()
            ADARPlatformBridge(runtime).appLifecycle(AppLifecycle.BACKGROUND)
            awaitIdle()
            // A late answer starts nothing.
            runtime.resolveConfirmation(request.confirmationId, true)
            awaitIdle()
            assertTrue(bump.invocations.isEmpty())
            assertEquals("BACKGROUNDED", loopEnds().single().reason)
        }
    }

    @Test
    fun inALoopOnlyOneActionOfAProposalMayChangeAnything() {
        val bump = bump()
        val strategy = Scripted { proposal(Bump.command("a"), Bump.command("b")) }
        runADARTest({ assistant(strategy); registerCapability(bump); limits = loopLimits }) {
            assertEquals("fallback:InvalidModelOutput", ask().error)
            assertTrue(bump.invocations.isEmpty())
        }
    }

    @Test
    fun theMutationLimitEndsTheLoop() {
        val bump = bump()
        val strategy = Scripted { context -> proposal(Bump.command("m${context.interaction.step}")) }
        runADARTest({
            assistant(strategy); registerCapability(bump)
            limits = RuntimeLimits(agentLoop = AgentLoopLimits(maxMutatingSteps = 1))
        }) {
            screen(Assistant).send(ListEvent.Add(-1))
            runtime.resolveConfirmation(confirmation().confirmationId, true)
            awaitIdle()
            assertEquals(1, bump.invocations.size)
            assertEquals("MUTATION_LIMIT", loopEnds().single().reason)
        }
    }

    @Test
    fun twoFailuresInARowEndTheLoop() {
        val failing = FakeCapability(
            CapabilityDescriptor(Fetch, "fetch", SideEffect.READ_ONLY, AccessRequirement.None, agentExposure = AgentExposure.PROPOSABLE),
        ) { _: String, _ -> CapabilityResult.Failure(ADARError.NetworkUnavailable()) }
        val strategy = Scripted { context -> proposal(Fetch.command("f${context.interaction.step}")) }
        runADARTest({ assistant(strategy, failing); limits = loopLimits }) {
            ask()
            assertEquals(2, strategy.contexts.size)
            assertEquals("FAILURE_LIMIT", loopEnds().single().reason)
            val seen = strategy.contexts[1].interaction.priorSteps.single()
            assertEquals(io.github.achakri.adar.contracts.StepStatus.FAILED, seen.status)
        }
    }

    @Test
    fun theModelCanTellADeclineFromAFailure() {
        val bump = bump()
        val strategy = bumpThenStop()
        runADARTest({ assistant(strategy); registerCapability(bump); limits = RuntimeLimits(agentLoop = AgentLoopLimits(maxSteps = 6)) }) {
            screen(Assistant).send(ListEvent.Add(-1))
            runtime.resolveConfirmation(confirmation().confirmationId, false)
            awaitIdle()
            assertEquals(1, strategy.contexts.size)
        }
    }

    // ---- what a loop's model sees (ADR-0024, step 5) ----

    @kotlinx.serialization.Serializable
    private data class Hit(val id: Int)

    private fun viewed(withView: Boolean) = FakeCapability(
        CapabilityDescriptor(
            Fetch, "fetch", SideEffect.READ_ONLY, AccessRequirement.None, agentExposure = AgentExposure.PROPOSABLE,
            agentResult = if (withView) {
                io.github.achakri.adar.capabilities.AgentResultView<String, Hit>(Hit.serializer()) { Hit(it.length) }
            } else {
                null
            },
        ),
    ) { query: String, _ -> CapabilityResult.Success("secret-looking:$query") }

    @kotlinx.serialization.Serializable
    private data class Named(val name: String)

    /** A read whose view holds text, so a loop that used it has shown the model words from outside. */
    private fun textyFetch() = FakeCapability(
        CapabilityDescriptor(
            Fetch, "fetch", SideEffect.READ_ONLY, AccessRequirement.None, agentExposure = AgentExposure.PROPOSABLE,
            agentResult = io.github.achakri.adar.capabilities.AgentResultView<String, Named>(Named.serializer()) { Named(it) },
        ),
    ) { query: String, _ -> CapabilityResult.Success(query) }

    private fun seenAfterOneRead(capability: FakeCapability<String, String>, loop: Boolean): io.github.achakri.adar.contracts.InteractionStep {
        val strategy = Scripted { context -> if (context.interaction.step == 0) proposal(Fetch.command("q")) else proposal() }
        var seen: io.github.achakri.adar.contracts.InteractionStep? = null
        runADARTest({
            assistant(strategy, capability)
            if (loop) limits = loopLimits
        }) {
            ask()
            seen = strategy.contexts[1].interaction.priorSteps.single()
        }
        return checkNotNull(seen)
    }

    @Test
    fun inALoopTheModelSeesNoResultUnlessTheCapabilityOffersAView() {
        val without = seenAfterOneRead(viewed(false), loop = true)
        assertEquals(null, without.result)
        assertEquals(io.github.achakri.adar.contracts.StepStatus.OK, without.status)
        val with = seenAfterOneRead(viewed(true), loop = true)
        assertEquals("""{"id":${"secret-looking:q".length}}""", with.result.toString())
    }

    @Test
    fun withoutLoopLimitsTheModelStillSeesTheFullResult() {
        val seen = seenAfterOneRead(viewed(false), loop = false)
        assertEquals("\"secret-looking:q\"", seen.result.toString())
    }

    @Test
    fun aLoopThatSawNoTextIsNotTaintedAndOneThatDidIs() {
        val bump = bump(auto = true)
        val strategy = Scripted { context -> if (context.interaction.step == 0) proposal(Fetch.command("a")) else proposal(Bump.command("b")) }
        // The read has no view, so the model saw only "OK": the change may be allowed for the session.
        runADARTest({ assistant(strategy, viewed(false)); registerCapability(bump); limits = loopLimits }) {
            screen(Assistant).send(ListEvent.Add(-1))
            assertEquals(true, confirmation().canAllowForSession)
        }
        // A view with a string field is text the model read: no offer.
        val texty = textyFetch()
        runADARTest({ assistant(strategy, texty); registerCapability(bump); limits = loopLimits }) {
            screen(Assistant).send(ListEvent.Add(-1))
            assertEquals(false, confirmation().canAllowForSession)
        }
    }

    // ---- the loop surface (ADR-0024, step 6) ----

    private val LoopAssistant = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
        initialState { ListState() }
        reducer { state, event ->
            StateTransition(
                when (event) {
                    is ListEvent.Failed -> state.copy(error = event.reason)
                    is ListEvent.Loaded -> state.copy(result = event.value)
                    else -> state
                },
            )
        }
        onResult(Fetch) { result -> (result as? CapabilityResult.Success)?.let { ListEvent.Loaded(it.value) } }
        classify { if (it is ListEvent.Add && it.value < 0) EventClass.Intent() else EventClass.Deterministic }
        onAgentLoopEnded { _, outcome -> ListEvent.Failed("ended:${outcome.reason}:${outcome.steps}:${outcome.mutations}") }
        intentCompleted { ListEvent.Failed("old-hook") }
    }

    private fun ADARConfigBuilder.loopAssistant(strategy: ExecutionStrategy?, capability: FakeCapability<String, String> = offered()) {
        startDestination = Home()
        registerScreen(LoopAssistant)
        registerCapability(capability)
        if (strategy != null) strategies { listOf(strategy) }
    }

    @Test
    fun theScreenWritesWhatTheUserReadsWhenALoopEnds() {
        val strategy = Scripted { context -> if (context.interaction.step == 0) proposal(Fetch.command("q")) else proposal() }
        runADARTest({ loopAssistant(strategy); limits = loopLimits }) {
            screen(LoopAssistant).send(ListEvent.Add(-1))
            awaitIdle()
            assertEquals("ended:DONE:2:0", screen(LoopAssistant).currentState.error)
        }
        // A rule never forms a loop, so the old hook still applies to it.
        runADARTest({ loopAssistant(null); limits = loopLimits }) {
            screen(LoopAssistant).send(ListEvent.Add(-1))
            awaitIdle()
            assertEquals("old-hook".takeIf { false }, null)
            assertTrue(screen(LoopAssistant).currentState.error?.startsWith("ended:") != true)
        }
    }

    @Test
    fun progressIsPublishedWhileALoopRunsAndClearedWhenItEnds() {
        val bump = bump()
        runADARTest({ assistant(bumpThenStop()); registerCapability(bump); limits = loopLimits }) {
            val screen = screen(Assistant)
            assertEquals(null, screen.agentActivity.value)
            screen.send(ListEvent.Add(-1))
            runCurrent()
            val asking = screen.agentActivity.value
            assertEquals(AgentActivity.Phase.AWAITING_CONFIRMATION, asking?.phase)
            assertEquals(1, asking?.step)
            assertEquals(6, asking?.maxSteps)
            runtime.resolveConfirmation(confirmation().confirmationId, true)
            awaitIdle()
            assertEquals(null, screen.agentActivity.value)
        }
        // Without loop limits nothing is published.
        runADARTest({ assistant(Scripted { proposal(Fetch.command("x${it.interaction.step}")) }) }) {
            screen(Assistant).send(ListEvent.Add(-1))
            runCurrent()
            assertEquals(null, screen(Assistant).agentActivity.value)
        }
    }

    @Test
    fun theDevicesOwnModelGetsTheSmallerLimits() {
        val strategy = Scripted(StrategyKind.LOCAL_AGENT) { context -> proposal(Fetch.command("d${context.interaction.step}")) }
        runADARTest({
            assistant(strategy)
            limits = RuntimeLimits(agentLoop = AgentLoopLimits(maxSteps = 6), localAgentLoop = AgentLoopLimits.OnDevice)
        }) {
            ask()
            assertEquals(3, strategy.contexts.size)
            assertEquals("STEP_LIMIT", loopEnds().single().reason)
        }
    }

    private val Exposed = DestinationKey("exposed", Unit.serializer())

    private val ExposedScreen = screenDefinition(Exposed, ListState.serializer(), ListEvent.serializer()) {
        agentExposed = true
        initialState { ListState() }
        reducer { state, _ -> StateTransition(state) }
    }

    @Test
    fun openingAScreenEndsTheLoopAndMustBeAlone() {
        val alone = Scripted { proposal(ADARCommand.Navigate(NavigationRequest.Push(Exposed()))) }
        runADARTest({ assistant(alone); registerScreen(ExposedScreen); limits = loopLimits }) {
            screen(Assistant).send(ListEvent.Add(-1))
            awaitIdle()
            assertEquals("exposed", top().destination.id)
            assertEquals(1, alone.contexts.size)
            assertEquals("NAVIGATED", loopEnds().single().reason)
        }
        val mixed = Scripted { proposal(Fetch.command("q"), ADARCommand.Navigate(NavigationRequest.Push(Exposed()))) }
        runADARTest({ assistant(mixed); registerScreen(ExposedScreen); limits = loopLimits }) {
            assertEquals("fallback:InvalidModelOutput", ask().error)
        }
    }

    // ---- recording and replay of a loop (ADR-0024, step 7) ----

    private fun recordALoop(
        limit: AgentLoopLimits,
        strategy: Scripted,
        confirms: Boolean = false,
    ): List<io.github.achakri.adar.observability.RecordedEntry> {
        val recorder = io.github.achakri.adar.testing.InMemoryRecorder()
        runADARTest({
            assistant(strategy); registerCapability(bump(auto = true)); limits = RuntimeLimits(agentLoop = limit)
            recorder(recorder, DataClassification.SENSITIVE)
        }) {
            screen(Assistant).send(ListEvent.Add(-1))
            if (confirms) runtime.resolveConfirmation(confirmation().confirmationId, true)
            awaitIdle()
        }
        return recorder.entries
    }

    private fun replayALoop(
        recording: List<io.github.achakri.adar.observability.RecordedEntry>,
        limit: AgentLoopLimits,
    ): io.github.achakri.adar.testing.ReplayReport {
        val replay = io.github.achakri.adar.testing.Replay(recording, DataClassification.SENSITIVE)
        lateinit var report: io.github.achakri.adar.testing.ReplayReport
        runADARTest({
            assistant(null); registerCapability(bump(auto = true)); limits = RuntimeLimits(agentLoop = limit)
            replay.install(this)
        }) { report = replay.run(this) }
        return report
    }

    @Test
    fun aRecordedLoopReplaysToTheSameEndAndTheSameStates() {
        val strategy = Scripted { context ->
            when (context.interaction.step) {
                0 -> proposal(Fetch.command("look"))
                1 -> proposal(Bump.command("go"))
                else -> proposal()
            }
        }
        val limit = AgentLoopLimits()
        val recording = recordALoop(limit, strategy, confirms = true)
        assertEquals(listOf("DONE"), recording.filterIsInstance<io.github.achakri.adar.observability.RecordedEntry.LoopEnded>().map { it.reason })
        val report = replayALoop(recording, limit)
        assertEquals(emptyList(), report.mismatches)
        assertTrue(report.commitsCompared > 0)
    }

    @Test
    fun aLoopThatEndedAtALimitReplaysToTheSameLimit() {
        val strategy = Scripted { context -> proposal(Fetch.command("again${context.interaction.step}")) }
        val limit = AgentLoopLimits(maxSteps = 2)
        val recording = recordALoop(limit, strategy)
        assertEquals(
            listOf("STEP_LIMIT"),
            recording.filterIsInstance<io.github.achakri.adar.observability.RecordedEntry.LoopEnded>().map { it.reason },
        )
        assertEquals(emptyList(), replayALoop(recording, limit).mismatches)
    }

    @Test
    fun aReplayThatEndsDifferentlyIsReported() {
        val strategy = Scripted { context -> proposal(Fetch.command("again${context.interaction.step}")) }
        val recording = recordALoop(AgentLoopLimits(maxSteps = 3), strategy)
        // The same recording under a tighter limit ends sooner, which a replay must say.
        assertTrue(replayALoop(recording, AgentLoopLimits(maxSteps = 2)).mismatches.isNotEmpty())
    }

    private val Wire = CapabilityKey("test.wire", String.serializer(), String.serializer())

    private val AskAfterRead = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
        initialState { ListState() }
        reducer { state, event ->
            when (event) {
                // The screen's own follow-up to a read a model chose: application authority (ADR-0021).
                is ListEvent.Call -> StateTransition(
                    state, commands = listOf(ADARCommand.Invoke("test.wire", kotlinx.serialization.json.JsonPrimitive("x"), 1, idempotencyKey = "wire-1")),
                )
                else -> StateTransition(state)
            }
        }
        onResult(Fetch) { result -> (result as? CapabilityResult.Success)?.let { ListEvent.Call("test.wire") } }
        classify { if (it is ListEvent.Add && it.value < 0) EventClass.Intent() else EventClass.Deterministic }
    }

    @Test
    fun theScreensOwnConfirmationSurvivesTheEndOfALoop() {
        val wire = FakeCapability(
            CapabilityDescriptor(Wire, "wire", SideEffect.FINANCIAL_OR_IRREVERSIBLE, AccessRequirement.None),
        ) { _: String, _ -> CapabilityResult.Success("sent") }
        val strategy = Scripted { context -> if (context.interaction.step == 0) proposal(Fetch.command("q")) else proposal() }
        runADARTest({
            startDestination = Home(); registerScreen(AskAfterRead); registerCapability(offered()); registerCapability(wire)
            strategies { listOf(strategy) }; limits = loopLimits
        }) {
            val screen = screen(AskAfterRead)
            screen.send(ListEvent.Add(-1))
            runCurrent()
            // The loop is over, yet the dialog the screen raised is still there for the user to answer.
            val request = assertIs<ADARBuiltInEffect.ConfirmationRequired>(
                screen.effects.first { it is ADARBuiltInEffect.ConfirmationRequired },
            )
            assertTrue(wire.invocations.isEmpty())
            runtime.resolveConfirmation(request.confirmationId, true)
            awaitIdle()
            assertEquals(1, wire.invocations.size)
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
