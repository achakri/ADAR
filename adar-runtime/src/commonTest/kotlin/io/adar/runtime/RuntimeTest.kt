package io.adar.runtime

import io.adar.contracts.ADARBuiltInEffect
import io.adar.contracts.ADARError
import io.adar.contracts.ADAREventEnvelope
import io.adar.contracts.ADARException
import io.adar.contracts.ADARProtocol
import io.adar.contracts.ADARSession
import io.adar.contracts.AccessRequirement
import io.adar.contracts.AppLifecycle
import io.adar.contracts.AuthRequirement
import io.adar.contracts.CapabilityResult
import io.adar.contracts.DenialReason
import io.adar.contracts.EventSource
import io.adar.contracts.NavigationRequest
import io.adar.contracts.ScreenLifecycle
import io.adar.contracts.SideEffect
import io.adar.contracts.invoke
import io.adar.observability.TelemetryEvent
import io.adar.testing.ADARTestScope
import io.adar.testing.runADARTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

private fun ADARTestScope.rejections() = telemetry.filterIsInstance<TelemetryEvent.EventRejected>()
private fun ADARTestScope.failures() = telemetry.filterIsInstance<TelemetryEvent.ExecutionFailed>()
private fun ADARTestScope.denials() =
    telemetry.filterIsInstance<TelemetryEvent.AuthorizationDecided>().filterNot { it.allowed }

private fun envelope(id: String, route: String?, type: String, payload: String, version: Int = 1) = ADAREventEnvelope(
    id, "c-$id", 0, EventSource.SYSTEM, route, type, ADARProtocol.json.parseToJsonElement(payload), version,
)

class RuntimeTest {
    @Test
    fun createValidatesConfiguration() = runTest {
        assertFailsWith<IllegalStateException> { ADAR.create { startDestination = Home() } }
        assertFailsWith<IllegalStateException> { ADAR.create { applicationId = "a" } }
        assertFailsWith<IllegalStateException> {
            ADAR.create { applicationId = "a"; startDestination = Home() }
        }
        assertFailsWith<IllegalStateException> {
            ADAR.create {
                applicationId = "a"
                startDestination = Home()
                registerScreen(HomeScreen)
                registerScreen(listScreen(Home))
            }
        }
    }

    @Test
    fun startPushesTheStartScreenImmediately() = runADARTest({ testApp() }) {
        runtime.start()
        assertEquals(1, runtime.applicationState.value.navigation.backStack.size)
        val snapshot = runtime.observeScreen(top().instanceId).value
        assertEquals(0, snapshot.revision)
        assertEquals(ListState(), snapshot.state)
    }

    @Test
    fun eventsAreReducedInOrder() = runADARTest({ testApp() }) {
        val screen = screen(HomeScreen)
        repeat(1_000) { screen.send(ListEvent.Add(it)) }
        awaitIdle()
        assertEquals((0 until 1_000).toList(), screen.currentState.log)
        assertEquals(1_000, runtime.observeScreen(screen.instanceId).value.revision)
    }

    @Test
    fun unchangedStateDoesNotBumpTheRevision() = runADARTest({ testApp() }) {
        val screen = screen(HomeScreen)
        screen.send(ListEvent.Notify)
        awaitIdle()
        assertEquals(0, runtime.observeScreen(screen.instanceId).value.revision)
        assertEquals(Notified, screen.effects.first())
    }

    @Test
    fun duplicateEventIdsAreDropped() = runADARTest({ testApp() }) {
        val screen = screen(HomeScreen)
        val event = envelope("dup", screen.instanceId, "list.add", """{"type":"list.add","value":1}""")
        runtime.dispatch(event)
        runtime.dispatch(event)
        awaitIdle()
        assertEquals(listOf(1), screen.currentState.log)
    }

    @Test
    fun badEnvelopesAreRejectedWithoutTouchingState() = runADARTest({ testApp(); strictMode = false }) {
        val screen = screen(HomeScreen)
        val id = screen.instanceId
        runtime.dispatch(envelope("1", id, "list.add", """{"type":"list.add","value":"x"}"""))
        runtime.dispatch(envelope("2", id, "list.add", """{"type":"list.add","value":1}""", version = 2))
        runtime.dispatch(envelope("3", id, "list.notify", """{"type":"list.add","value":1}"""))
        runtime.dispatch(envelope("4", id, "list.nope", """{"type":"list.nope"}"""))
        runtime.dispatch(envelope("5", "gone", "list.add", """{"type":"list.add","value":1}"""))
        awaitIdle()
        assertEquals(ListState(), screen.currentState)
        assertEquals(5, rejections().size)
    }

    @Test
    fun aThrowingOrInvalidReducerKeepsStateAndTheLaneSurvives() = runADARTest({ testApp(); strictMode = false }) {
        val screen = screen(HomeScreen)
        screen.send(ListEvent.Explode)
        screen.send(ListEvent.Invalid)
        screen.send(ListEvent.Add(1))
        awaitIdle()
        assertEquals(ListState(log = listOf(1)), screen.currentState)
        assertEquals(2, failures().size)
    }

    @Test
    fun lifecycleEventsAreMapped() = runADARTest({ testApp() }) {
        val screen = screen(HomeScreen)
        screen.lifecycle(ScreenLifecycle.APPEAR)
        screen.lifecycle(ScreenLifecycle.DISAPPEAR)
        awaitIdle()
        assertEquals(1, screen.currentState.appearances)
    }

    @Test
    fun capabilityResultsComeBackAsEvents() = runADARTest({ testApp() }) {
        val screen = screen(HomeScreen)
        screen.send(ListEvent.Load("a"))
        awaitIdle()
        assertEquals("result:a", screen.currentState.result)
    }

    @Test
    fun navigationCreatesAndDisposesScreens() = runADARTest({ testApp() }) {
        val home = screen(HomeScreen)
        home.send(ListEvent.Add(1))
        home.send(ListEvent.Open("detail"))
        awaitIdle()
        val detail = screen(DetailScreen)
        assertEquals(ListState(), detail.currentState)

        runtime.navigate(NavigationRequest.Pop)
        awaitIdle()
        assertFalse(detail.isActive)
        assertEquals(listOf(1), screen(HomeScreen).currentState.log)
        assertFailsWith<ADARException> { runtime.attach(detail.instanceId) }
        assertNull(DetailScreen.attachOrNull(runtime, detail.instanceId))

        detail.send(ListEvent.Add(9))
        awaitIdle()
        assertEquals(ListState(), detail.currentState)
        assertEquals(1, rejections().size)
    }

    @Test
    fun attachingWithTheWrongDefinitionFails() = runADARTest({ testApp() }) {
        assertFailsWith<IllegalArgumentException> { DetailScreen.attach(runtime, top().instanceId) }
    }

    @Test
    fun protectedDestinationsAreGuarded() = runADARTest({ testApp() }) {
        screen(HomeScreen).send(ListEvent.Open("private"))
        awaitIdle()
        assertEquals("home", top().destination.id)
        val effect = assertIs<ADARBuiltInEffect.ErrorOccurred>(screen(HomeScreen).effects.first())
        assertEquals(DenialReason.NOT_AUTHENTICATED, assertIs<ADARError.UnauthorizedOperation>(effect.error).reason)

        session.value = ADARSession.Authenticated(1, "user", emptySet(), 0, null)
        runtime.navigate(Private())
        awaitIdle()
        assertEquals("private", top().destination.id)
    }

    @Test
    fun unknownSideEffectingAndUnauthorizedCapabilitiesNeverRun() {
        val protected = fetch(access = AccessRequirement(AuthRequirement.AUTHENTICATED))
        runADARTest({ testApp(protected) }) {
            val screen = screen(HomeScreen)
            screen.send(ListEvent.Load("a"))
            screen.send(ListEvent.Call("test.unknown"))
            awaitIdle()
            assertEquals(
                listOf(DenialReason.NOT_AUTHENTICATED, DenialReason.UNKNOWN_CAPABILITY).toSet(),
                denials().map { it.reason }.toSet(),
            )
            assertTrue(protected.invocations.isEmpty())
        }
        val write = fetch(sideEffect = SideEffect.REVERSIBLE)
        runADARTest({ testApp(write) }) {
            screen(HomeScreen).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals("UnauthorizedOperation", screen(HomeScreen).currentState.error)
            assertTrue(write.invocations.isEmpty())
        }
    }

    @Test
    fun capabilityFailuresAreTyped() {
        runADARTest({ testApp(fetch { _, _ -> error("db down") }); strictMode = false }) {
            screen(HomeScreen).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals("CapabilityExecutionFailed", screen(HomeScreen).currentState.error)
        }
        runADARTest({ testApp(fetch(timeout = 50.milliseconds)) }) {
            screen(HomeScreen).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals("ExecutionTimeout", screen(HomeScreen).currentState.error)
        }
        // A timeout raised inside the capability is a failure, not a silent cancellation.
        runADARTest({ testApp(fetch { _, _ -> withTimeout(1) { delay(10); CapabilityResult.Success("") } }) }) {
            screen(HomeScreen).send(ListEvent.Load("a"))
            awaitIdle()
            assertEquals("CapabilityExecutionFailed", screen(HomeScreen).currentState.error)
        }
    }

    @Test
    fun theLatestSupersedingCommandWins() {
        // The first request is slower, so without supersede it would overwrite the second.
        val capability = fetch { query, _ ->
            delay(if (query == "old") 200 else 50)
            CapabilityResult.Success(query)
        }
        runADARTest({ testApp(capability) }) {
            val screen = screen(HomeScreen)
            screen.send(ListEvent.Load("old", supersede = true))
            screen.send(ListEvent.Load("new", supersede = true))
            awaitIdle()
            assertEquals("new", screen.currentState.result)
            assertNull(screen.currentState.error)
            assertIs<ADARError.StaleStateUpdate>(failures().single().error)
        }
    }

    @Test
    fun cancellingByCorrelationIdReportsToTheScreen() = runADARTest({ testApp() }) {
        val screen = screen(HomeScreen)
        val correlation = screen.send(ListEvent.Load("a"))
        runCurrent()
        runtime.cancel(correlation)
        awaitIdle()
        assertEquals("OperationCancelled", screen.currentState.error)
        assertNull(screen.currentState.result)
    }

    @Test
    fun disposingAScreenCancelsItsReads() {
        var finished = false
        val capability = fetch { _, _ ->
            delay(100)
            finished = true
            CapabilityResult.Success("late")
        }
        runADARTest({ testApp(capability) }) {
            runtime.navigate(io.adar.contracts.Destination("detail", Home().params))
            awaitIdle()
            screen(DetailScreen).send(ListEvent.Load("a"))
            runCurrent()
            runtime.navigate(NavigationRequest.Pop)
            awaitIdle()
            assertFalse(finished)
        }
    }

    @Test
    fun concurrentOperationsAreLimited() {
        var running = 0
        var peak = 0
        val capability = fetch { _, _ ->
            peak = maxOf(peak, ++running)
            delay(100)
            running--
            CapabilityResult.Success("ok")
        }
        runADARTest({ testApp(capability) }) {
            val screen = screen(HomeScreen)
            repeat(9) { screen.send(ListEvent.Load("$it")) }
            awaitIdle()
            assertEquals(8, peak)
            assertEquals(9, capability.invocations.size)
        }
    }

    @Test
    fun watchDeliversCurrentStateThenUpdates() = runADARTest({ testApp() }) {
        val screen = screen(HomeScreen)
        val states = mutableListOf<ListState>()
        val effects = mutableListOf<Any>()
        val subscription = screen.watch(states::add, effects::add)
        awaitIdle()
        screen.send(ListEvent.Add(1))
        screen.send(ListEvent.Notify)
        awaitIdle()
        assertEquals(listOf(emptyList(), listOf(1)), states.map { it.log })
        assertEquals<List<Any>>(listOf(Notified), effects)

        subscription.close()
        screen.send(ListEvent.Add(2))
        awaitIdle()
        assertEquals(2, states.size)
    }

    @Test
    fun theBridgeReportsApplicationState() = runADARTest({ testApp() }) {
        val bridge = ADARPlatformBridge(runtime)
        val lifecycles = mutableListOf<AppLifecycle>()
        bridge.watchApplication { lifecycles += it.lifecycle }
        awaitIdle()
        bridge.appLifecycle(AppLifecycle.FOREGROUND)
        awaitIdle()
        assertEquals(listOf(AppLifecycle.STARTING, AppLifecycle.FOREGROUND), lifecycles)
    }
}
