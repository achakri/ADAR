package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.Capability
import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.ConfirmationRequirement
import io.github.achakri.adar.capabilities.RetryPolicy
import io.github.achakri.adar.contracts.ADARBuiltInEffect
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.Destination
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.OperationPhase
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.testing.ADARTestScope
import io.github.achakri.adar.testing.FakeCapability
import io.github.achakri.adar.testing.runADARTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private fun ADARTestScope.phases() = runtime.applicationState.value.operations.map { it.phase }

private fun ADARTestScope.error() = screen(HomeScreen).currentState.error

private suspend fun ADARScreen<ListState, ListEvent>.confirmation() =
    assertIs<ADARBuiltInEffect.ConfirmationRequired>(effects.first())

private fun slowWrite(sideEffect: SideEffect = SideEffect.REVERSIBLE) = fetch(sideEffect = sideEffect) { query, _ ->
    delay(100)
    CapabilityResult.Success("done:$query")
}

/** Sends a Fetch command with an explicit idempotency key. */
private val Keyed = screenDefinition(Home, ListState.serializer(), ListEvent.serializer()) {
    initialState { ListState() }
    reducer { state, event ->
        when (event) {
            is ListEvent.Load -> io.github.achakri.adar.state.StateTransition(
                state,
                commands = listOf(Fetch.command(event.query, idempotencyKey = "key")),
            )
            is ListEvent.Loaded -> io.github.achakri.adar.state.StateTransition(state.copy(log = state.log + 1, result = event.value))
            is ListEvent.Failed -> io.github.achakri.adar.state.StateTransition(state.copy(error = event.reason))
            else -> io.github.achakri.adar.state.StateTransition(state)
        }
    }
    onResult(Fetch) { result ->
        when (result) {
            is CapabilityResult.Success -> ListEvent.Loaded(result.value)
            is CapabilityResult.Failure -> ListEvent.Failed(result.error::class.simpleName!!)
        }
    }
}

private fun ADARConfigBuilder.keyedApp(capability: Capability<String, String>) {
    startDestination = Home()
    registerScreen(Keyed)
    registerCapability(capability)
}

class OperationsTest {
    @Test
    fun sideEffectsRunAndAreVisibleInApplicationState() = runADARTest({ testApp(slowWrite()) }) {
        screen(HomeScreen).send(ListEvent.Load("a"))
        runCurrent()
        assertEquals(listOf(OperationPhase.RUNNING), phases())
        awaitIdle()
        assertEquals(listOf(OperationPhase.SUCCEEDED), phases())
        assertEquals("done:a", screen(HomeScreen).currentState.result)
    }

    @Test
    fun aSubmittedOperationSurvivesItsScreen() {
        var finished = false
        val capability = fetch(sideEffect = SideEffect.REVERSIBLE) { _, _ ->
            delay(100)
            finished = true
            CapabilityResult.Success("ok")
        }
        runADARTest({ testApp(capability) }) {
            runtime.navigate(Destination("detail", Home().params))
            awaitIdle()
            screen(DetailScreen).send(ListEvent.Load("a"))
            runCurrent()
            runtime.navigate(NavigationRequest.Pop)
            runCurrent()
            awaitIdle()
            assertTrue(finished)
            val operation = runtime.applicationState.value.operations.single()
            assertEquals(OperationPhase.SUCCEEDED, operation.phase)
            assertTrue(operation.detached)
        }
    }

    @Test
    fun cancellingDoesNotStopARunningSideEffect() = runADARTest({ testApp(slowWrite()) }) {
        val correlation = screen(HomeScreen).send(ListEvent.Load("a"))
        runCurrent()
        runtime.cancel(correlation)
        awaitIdle()
        assertNull(error())
        assertEquals("done:a", screen(HomeScreen).currentState.result)
    }

    @Test
    fun theSameKeyExecutesOnce() {
        val capability = slowWrite()
        runADARTest({ keyedApp(capability) }) {
            val screen = screen(Keyed)
            screen.send(ListEvent.Load("a"))
            screen.send(ListEvent.Load("a"))
            awaitIdle()
            // Both callers hear the outcome; the operation happened once.
            assertEquals(1, capability.invocations.size)
            assertEquals(2, screen.currentState.log.size)
            screen.send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals(1, capability.invocations.size)
        }
    }

    @Test
    fun aKeyReusedWithDifferentInputIsRefused() {
        val capability = slowWrite()
        runADARTest({ keyedApp(capability) }) {
            val screen = screen(Keyed)
            screen.send(ListEvent.Load("a"))
            awaitIdle()
            screen.send(ListEvent.Load("b"))
            awaitIdle()
            assertEquals("SchemaValidationFailed", screen.currentState.error)
            assertEquals(1, capability.invocations.size)
        }
    }

    @Test
    fun cachedResultsExpire() {
        val capability = slowWrite()
        runADARTest({ keyedApp(capability) }) {
            screen(Keyed).send(ListEvent.Load("a"))
            awaitIdle()
            testScope.testScheduler.advanceTimeBy(6.minutes)
            screen(Keyed).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals(2, capability.invocations.size)
        }
    }

    @Test
    fun financialCommandsNeedAnExplicitKey() {
        val capability = slowWrite(SideEffect.FINANCIAL_OR_IRREVERSIBLE)
        runADARTest({ testApp(capability) }) {
            screen(HomeScreen).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals("SchemaValidationFailed", error())
            assertTrue(capability.invocations.isEmpty())
        }
    }

    @Test
    fun nothingFinancialRunsWithoutApproval() {
        val capability = slowWrite(SideEffect.FINANCIAL_OR_IRREVERSIBLE)
        runADARTest({ keyedApp(capability) }) {
            val screen = screen(Keyed)
            screen.send(ListEvent.Load("a"))
            runCurrent()
            val request = screen.confirmation()
            assertEquals("fetch", request.summary)
            assertEquals(listOf(OperationPhase.AWAITING_CONFIRMATION), phases())
            assertTrue(capability.invocations.isEmpty())
            runtime.resolveConfirmation(request.confirmationId, true)
            awaitIdle()
            assertEquals(1, capability.invocations.size)
            assertEquals(listOf(OperationPhase.SUCCEEDED), phases())
        }
    }

    @Test
    fun declinedTimedOutCancelledAndAbandonedConfirmationsNeverExecute() {
        val capability = slowWrite(SideEffect.FINANCIAL_OR_IRREVERSIBLE)
        runADARTest({ keyedApp(capability) }) {
            val screen = screen(Keyed)
            screen.send(ListEvent.Load("a"))
            runCurrent()
            runtime.resolveConfirmation(screen.confirmation().confirmationId, false)
            awaitIdle()
            assertEquals("UnauthorizedOperation", screen.currentState.error)

            // Left unanswered: awaitIdle runs the confirmation timeout.
            screen.send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals("OperationCancelled", screen.currentState.error)

            val correlation = screen.send(ListEvent.Load("a"))
            runCurrent()
            val stale = screen.confirmation()
            runtime.cancel(correlation)
            runCurrent()
            runtime.resolveConfirmation(stale.confirmationId, true)
            awaitIdle()
            assertTrue(capability.invocations.isEmpty())
            assertTrue(phases().all { it == OperationPhase.FAILED })
        }
    }

    @Test
    fun closingTheScreenOrSigningOutAbandonsAPendingConfirmation() {
        val capability = slowWrite(SideEffect.REVERSIBLE).let {
            FakeCapability(
                CapabilityDescriptor(
                    Fetch, "fetch", SideEffect.REVERSIBLE, AccessRequirement.None,
                    confirmation = ConfirmationRequirement.ALWAYS,
                ),
            ) { query: String, _ -> CapabilityResult.Success(query) }
        }
        runADARTest({ testApp(capability) }) {
            runtime.navigate(Destination("detail", Home().params))
            awaitIdle()
            val detail = screen(DetailScreen)
            detail.send(ListEvent.Load("a"))
            runCurrent()
            val request = detail.confirmation()
            runtime.navigate(NavigationRequest.Pop)
            runCurrent()
            runtime.resolveConfirmation(request.confirmationId, true)
            awaitIdle()
            assertEquals(listOf(OperationPhase.FAILED), phases())
            assertTrue(capability.invocations.isEmpty())
        }
        runADARTest({ testApp(capability) }) {
            val screen = screen(HomeScreen)
            screen.send(ListEvent.Load("a"))
            runCurrent()
            val request = screen.confirmation()
            session.value = ADARSession.Authenticated(1, "someone", emptySet(), 0, null)
            runCurrent()
            runtime.resolveConfirmation(request.confirmationId, true)
            awaitIdle()
            assertEquals("UnauthorizedOperation", error())
            assertTrue(capability.invocations.isEmpty())
        }
    }

    @Test
    fun timeoutsAndThrowsLeaveTheOutcomeUnknown() {
        val slow = fetch(sideEffect = SideEffect.REVERSIBLE, timeout = 10.milliseconds) { _, _ ->
            delay(1.seconds)
            CapabilityResult.Success("never")
        }
        runADARTest({ testApp(slow) }) {
            screen(HomeScreen).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals("ExecutionTimeout", error())
            assertEquals(listOf(OperationPhase.OUTCOME_UNKNOWN), phases())
        }
        runADARTest({ testApp(fetch(sideEffect = SideEffect.REVERSIBLE) { _, _ -> error("connection reset") }) }) {
            screen(HomeScreen).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals(listOf(OperationPhase.OUTCOME_UNKNOWN), phases())
        }
    }

    @Test
    fun readOnlyCallsRetryRetryableFailuresWithBackoff() {
        val times = mutableListOf<Long>()
        var scope: ADARTestScope? = null
        val capability = FakeCapability(
            CapabilityDescriptor(
                Fetch, "fetch", SideEffect.READ_ONLY, AccessRequirement.None,
                retry = RetryPolicy(maxAttempts = 3, initialDelay = 100.milliseconds, multiplier = 2.0),
            ),
        ) { _: String, context: CapabilityContext ->
            times += scope!!.testScope.testScheduler.currentTime
            if (context.attempt < 3) {
                CapabilityResult.Failure(ADARError.NetworkUnavailable())
            } else {
                CapabilityResult.Success("third time")
            }
        }
        runADARTest({ testApp(capability) }) {
            scope = this
            screen(HomeScreen).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals("third time", screen(HomeScreen).currentState.result)
            assertEquals(listOf(0L, 100L, 300L), times)
        }
    }

    @Test
    fun authorizersCanDeny() {
        val capability = slowWrite()
        runADARTest({
            testApp(capability)
            authorizer { descriptor, _, _ ->
                io.github.achakri.adar.security.PolicyDecision.Deny(
                    ADARError.UnauthorizedOperation(descriptor.id, io.github.achakri.adar.contracts.DenialReason.AUTHORIZER_DENIED),
                )
            }
        }) {
            screen(HomeScreen).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals("UnauthorizedOperation", error())
            assertTrue(capability.invocations.isEmpty())
            assertTrue(phases().isEmpty())
        }
    }

    @Test
    fun aDeniedCommandNeverReachesDomainValidation() {
        var validated = false
        val capability = object : Capability<String, String> {
            override val descriptor = CapabilityDescriptor(Fetch, "fetch", SideEffect.READ_ONLY)

            override fun validate(input: String): List<String> {
                validated = true
                return emptyList()
            }

            override suspend fun execute(input: String, context: CapabilityContext) = CapabilityResult.Success(input)
        }
        runADARTest({
            startDestination = Home()
            registerScreen(HomeScreen)
            registerCapability(capability)
        }) {
            screen(HomeScreen).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals("UnauthorizedOperation", error())
            assertEquals(false, validated)
        }
    }
}
