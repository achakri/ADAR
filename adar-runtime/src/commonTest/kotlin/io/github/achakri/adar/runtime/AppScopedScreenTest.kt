@file:OptIn(ADARExtensionApi::class)

package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.StreamCapability
import io.github.achakri.adar.contracts.ADARExtensionApi
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.AuthRequirement
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.Classified
import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.Destination
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.StreamUpdate
import io.github.achakri.adar.contracts.SessionProvider
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.contracts.observe
import io.github.achakri.adar.observability.RecordedEntry
import io.github.achakri.adar.state.StateTransition
import io.github.achakri.adar.testing.InMemoryRecorder
import io.github.achakri.adar.testing.Replay
import io.github.achakri.adar.testing.runADARTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@Serializable
private data class QueueState(val ticks: Int = 0, val notes: List<String> = emptyList()) : ADARScreenState

@Serializable
private sealed class QueueEvent : ADARScreenEvent {
    @Serializable @SerialName("queue.start") data object Start : QueueEvent()
    @Serializable @SerialName("queue.note") data class Note(@Classified(DataClassification.INTERNAL) val text: String) : QueueEvent()
    @Serializable @SerialName("queue.tick") data class Tick(val n: Int) : QueueEvent()
}

private val Queue = DestinationKey("queue", Unit.serializer())
private val TickKey = CapabilityKey("queue.timer", Unit.serializer(), Int.serializer())

private class Timer : StreamCapability<Unit, Int> {
    var opened = 0
    var running = 0
    override val descriptor = CapabilityDescriptor(
        TickKey, "ticks", SideEffect.READ_ONLY, AccessRequirement.None, timeout = 5.seconds,
    )

    override fun open(input: Unit, context: CapabilityContext): Flow<CapabilityResult<Int>> = flow {
        opened++
        running++
        try {
            var n = 0
            // Bounded, because runADARTest advances until idle after the test body.
            while (n < 50) {
                delay(1000)
                emit(CapabilityResult.Success(++n))
            }
        } finally {
            running--
        }
    }
}

private fun queue(persist: Boolean = false) = screenDefinition(Queue, QueueState.serializer(), QueueEvent.serializer()) {
    persistState = persist
    initialState { QueueState() }
    reducer { state, event ->
        when (event) {
            QueueEvent.Start -> StateTransition(state, streams = listOf(TickKey.observe(Unit, "timer")))
            is QueueEvent.Note -> StateTransition(state.copy(notes = state.notes + event.text))
            is QueueEvent.Tick -> StateTransition(state.copy(ticks = event.n))
        }
    }
    onStream(TickKey) { (it as? StreamUpdate.Value)?.let { v -> QueueEvent.Tick(v.value) } }
}

private fun user(name: String, epoch: Long) = ADARSession.Authenticated(epoch, name, emptySet(), 0, null)

private fun ADARConfigBuilder.app(
    timer: Timer,
    screen: ScreenDefinition<Unit, QueueState, QueueEvent> = queue(),
    onChange: OnSubjectChange = OnSubjectChange.RESET,
) {
    testApp()
    registerStream(timer)
    registerAppScreen(screen, onChange)
}

private val detail = Destination("detail", Home().params)

class AppScopedScreenTest {
    @Test
    fun stateAndTimerSurviveNavigationAndTwoScreensCanObserveIt() {
        val timer = Timer()
        val definition = queue()
        runADARTest({ app(timer, definition) }) {
            val appScreen = definition.attachAppScoped(runtime)
            appScreen.send(QueueEvent.Start)
            appScreen.send(QueueEvent.Note("a"))
            runtime.navigate(detail)
            runCurrent()
            testScope.testScheduler.advanceTimeBy(3500)
            runCurrent()
            assertEquals(3, appScreen.currentState.ticks)

            // A second observer sees the same instance.
            val second = definition.attach(runtime, "queue")
            assertEquals(appScreen.currentState, second.currentState)
            assertEquals(appScreen.currentState, runtime.observeScreen("queue").value.state)

            runtime.navigate(NavigationRequest.Pop)
            runtime.navigate(NavigationRequest.ResetTo(Home()))
            awaitIdleKeepingTime()
            assertTrue(appScreen.isActive)
            assertEquals(listOf("a"), second.currentState.notes)
            assertEquals(1, timer.opened)
            assertEquals(listOf("home"), runtime.applicationState.value.navigation.backStack.map { it.destination.id })
        }
    }

    // advanceUntilIdle would never return with a timer that runs forever.
    private fun io.github.achakri.adar.testing.ADARTestScope.awaitIdleKeepingTime() = runCurrent()

    @Test
    fun itCannotBeNavigatedTo() {
        val timer = Timer()
        runADARTest({ app(timer) }) {
            runtime.navigate(Destination("queue", Home().params))
            runCurrent()
            assertEquals(listOf("home"), runtime.applicationState.value.navigation.backStack.map { it.destination.id })
        }
    }

    @Test
    fun aSubjectChangeResetsItByDefault() {
        val timer = Timer()
        val definition = queue()
        runADARTest({ app(timer, definition) }) {
            session.value = user("a", 1)
            runCurrent()
            val before = definition.attachAppScoped(runtime)
            before.send(QueueEvent.Start)
            before.send(QueueEvent.Note("a"))
            testScope.testScheduler.advanceTimeBy(2500)
            runCurrent()
            assertEquals(2, before.currentState.ticks)

            session.value = user("b", 2)
            runCurrent()
            assertFalse(before.isActive)
            assertEquals(0, timer.running, "the old stream kept running")
            val after = definition.attachAppScoped(runtime)
            assertTrue(after.isActive)
            assertEquals(QueueState(), after.currentState)
            testScope.testScheduler.advanceTimeBy(5000)
            runCurrent()
            assertEquals(QueueState(), after.currentState, "the new instance must not run the old timer")
            assertEquals(0, timer.running)
        }
    }

    @Test
    fun signingOutResetsItToo() {
        val timer = Timer()
        val definition = queue()
        runADARTest({ app(timer, definition) }) {
            session.value = user("a", 1)
            runCurrent()
            definition.attachAppScoped(runtime).send(QueueEvent.Note("a"))
            runCurrent()
            session.value = ADARSession.Anonymous(2)
            runCurrent()
            assertEquals(QueueState(), definition.attachAppScoped(runtime).currentState)
        }
    }

    @Test
    fun aRefreshOfTheSameUserKeepsItEvenWhenResetting() {
        val timer = Timer()
        val definition = queue()
        runADARTest({ app(timer, definition) }) {
            session.value = user("a", 1)
            runCurrent()
            definition.attachAppScoped(runtime).send(QueueEvent.Note("a"))
            runCurrent()
            session.value = user("a", 2)
            runCurrent()
            assertEquals(listOf("a"), definition.attachAppScoped(runtime).currentState.notes)
        }
    }

    @Test
    fun keepSurvivesASubjectChangeAndKeepsItsTimer() {
        val timer = Timer()
        val definition = queue()
        runADARTest({ app(timer, definition, OnSubjectChange.KEEP) }) {
            session.value = user("a", 1)
            runCurrent()
            val screen = definition.attachAppScoped(runtime)
            screen.send(QueueEvent.Start)
            screen.send(QueueEvent.Note("a"))
            testScope.testScheduler.advanceTimeBy(1500)
            runCurrent()
            session.value = user("b", 2)
            runCurrent()
            testScope.testScheduler.advanceTimeBy(2000)
            runCurrent()
            assertTrue(screen.isActive)
            assertEquals(3, screen.currentState.ticks)
            assertEquals(listOf("a"), screen.currentState.notes)
            assertEquals(1, timer.opened)
        }
    }

    @Test
    fun eventsAreRecordedAndReplayed() {
        val recorder = InMemoryRecorder()
        val definition = queue()
        runADARTest({ app(Timer(), definition); recorder(recorder) }) {
            val screen = definition.attachAppScoped(runtime)
            runtime.navigate(detail)
            runCurrent()
            screen.send(QueueEvent.Note("x"))
            screen.send(QueueEvent.Note("y"))
            runCurrent()
        }
        val screens = recorder.entries.filterIsInstance<RecordedEntry.Screen>()
        assertEquals(listOf("queue", "home", "detail"), screens.map { it.screenId })
        assertEquals(2, recorder.entries.count { it is RecordedEntry.Input })
        assertEquals(2, recorder.entries.count { it is RecordedEntry.Commit && it.instanceId == "queue" })

        val replay = Replay(recorder.entries)
        runADARTest({ app(Timer(), definition); replay.install(this) }) {
            val report = replay.run(this)
            assertEquals(emptyList(), report.mismatches)
            assertEquals(listOf("x", "y"), definition.attachAppScoped(runtime).currentState.notes)
        }
    }

    @Test
    fun savedStateIsRestoredOnlyWhenOptedIn() {
        val persisted = queue(persist = true)
        var saved = ""
        runADARTest({ app(Timer(), persisted) }) {
            persisted.attachAppScoped(runtime).send(QueueEvent.Note("keep"))
            runCurrent()
            saved = ADARPlatformBridge(runtime).saveState()
        }
        for ((definition, expected) in listOf(persisted to listOf("keep"), queue(persist = false) to emptyList())) {
            runTest {
                val dispatcher = StandardTestDispatcher(testScheduler)
                val runtime = ADAR.create {
                    applicationId = "t"
                    restoredState = saved
                    dispatchers = ADARDispatchers(dispatcher, dispatcher)
                    app(Timer(), definition)
                }
                runtime.start()
                assertEquals(expected, definition.attachAppScoped(runtime).currentState.notes)
                runtime.shutdown()
            }
        }
    }

    @Test
    fun savedStateIsNotRestoredForAnotherUser() {
        val persisted = queue(persist = true)
        var saved = ""
        runADARTest({ app(Timer(), persisted); sessionProvider = SessionProvider { MutableStateFlow(user("a", 1)) } }) {
            persisted.attachAppScoped(runtime).send(QueueEvent.Note("secret"))
            runCurrent()
            saved = ADARPlatformBridge(runtime).saveState()
        }
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val runtime = ADAR.create {
                applicationId = "t"
                restoredState = saved
                dispatchers = ADARDispatchers(dispatcher, dispatcher)
                sessionProvider = SessionProvider { MutableStateFlow(user("b", 1)) }
                app(Timer(), persisted)
            }
            runtime.start()
            assertEquals(QueueState(), persisted.attachAppScoped(runtime).currentState)
            runtime.shutdown()
        }
    }

    @Test
    fun shutdownLeavesNothingRunning() {
        val timer = Timer()
        val definition = queue()
        runADARTest({ app(timer, definition) }) {
            val screen = definition.attachAppScoped(runtime)
            screen.send(QueueEvent.Start)
            testScope.testScheduler.advanceTimeBy(1500)
            runCurrent()
            assertEquals(1, timer.running)
            runtime.shutdown()
            runCurrent()
            assertFalse(screen.isActive)
            assertEquals(0, timer.running)
            assertFailsWith<io.github.achakri.adar.contracts.ADARException> { definition.attachAppScoped(runtime) }
        }
    }

    @Test
    fun itsVisibleStreamsPauseInTheBackgroundAndResume() {
        val timer = Timer()
        val definition = queue()
        runADARTest({ app(timer, definition) }) {
            val screen = definition.attachAppScoped(runtime)
            screen.send(QueueEvent.Start)
            runCurrent()
            assertEquals(1, timer.running)
            val internal = runtime as io.github.achakri.adar.runtime.internal.DefaultADARRuntime
            internal.postLifecycle(io.github.achakri.adar.contracts.AppLifecycle.BACKGROUND)
            runCurrent()
            assertEquals(0, timer.running)
            internal.postLifecycle(io.github.achakri.adar.contracts.AppLifecycle.FOREGROUND)
            runCurrent()
            assertEquals(1, timer.running)
            assertEquals(2, timer.opened)
        }
    }

    @Test
    fun registrationIsChecked() {
        val clash = screenDefinition(Home, QueueState.serializer(), QueueEvent.serializer()) {
            initialState { QueueState() }
            reducer { state, _ -> StateTransition(state) }
        }
        assertFailsWith<IllegalStateException> {
            ADAR.create { applicationId = "t"; testApp(); registerAppScreen(clash) }
        }
        assertFailsWith<IllegalStateException> {
            ADAR.create { applicationId = "t"; testApp(); registerAppScreen(queue()); registerAppScreen(queue()) }
        }
        val guarded = screenDefinition(Queue, QueueState.serializer(), QueueEvent.serializer()) {
            access = AccessRequirement(AuthRequirement.AUTHENTICATED)
            initialState { QueueState() }
            reducer { state, _ -> StateTransition(state) }
        }
        assertFailsWith<IllegalStateException> {
            ADAR.create { applicationId = "t"; testApp(); registerAppScreen(guarded) }
        }
    }
}
