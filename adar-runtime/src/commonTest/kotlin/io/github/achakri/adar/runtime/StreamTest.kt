@file:OptIn(ADARExtensionApi::class)

package io.github.achakri.adar.runtime

import io.github.achakri.adar.capabilities.AgentExposure
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.RetryPolicy
import io.github.achakri.adar.contracts.ADARContext
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADARExtensionApi
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.AppLifecycle
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.EventClass
import io.github.achakri.adar.contracts.ExecutionResult
import io.github.achakri.adar.contracts.ExecutionStrategy
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.StrategyKind
import io.github.achakri.adar.contracts.StreamActivity
import io.github.achakri.adar.contracts.StreamCommand
import io.github.achakri.adar.contracts.StreamUpdate
import io.github.achakri.adar.contracts.invoke
import io.github.achakri.adar.contracts.observe
import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.observability.RecordedEntry
import io.github.achakri.adar.observability.StreamStopReason
import io.github.achakri.adar.observability.TelemetryEvent
import io.github.achakri.adar.state.StateTransition
import io.github.achakri.adar.observability.parseRecording
import io.github.achakri.adar.observability.toJsonLines
import io.github.achakri.adar.testing.FakeStream
import io.github.achakri.adar.testing.InMemoryRecorder
import io.github.achakri.adar.testing.Replay
import io.github.achakri.adar.testing.runADARTest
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
private data class FeedState(
    val log: List<String> = emptyList(),
    val failure: String? = null,
    val completed: Boolean = false,
) : ADARScreenState

@Serializable
private sealed class FeedEvent : ADARScreenEvent {
    @Serializable @SerialName("feed.watch")
    data class Watch(val topic: String, val always: Boolean = false, val key: String = "feed") : FeedEvent()
    @Serializable @SerialName("feed.stop") data object Stop : FeedEvent()
    @Serializable @SerialName("feed.tap") data object Tap : FeedEvent()
    @Serializable @SerialName("feed.value") data class Value(val value: String) : FeedEvent()
    @Serializable @SerialName("feed.failed") data class Failed(val reason: String) : FeedEvent()
    @Serializable @SerialName("feed.done") data object Done : FeedEvent()
    @Serializable @SerialName("feed.ask") data object Ask : FeedEvent()
}

private val Feed = DestinationKey("feed", Unit.serializer())
private val Other = DestinationKey("other", Unit.serializer())
private val Topic = CapabilityKey("feed.topic", String.serializer(), String.serializer())

private fun reason(error: ADARError) =
    (error as? ADARError.UnauthorizedOperation)?.reason?.name ?: error::class.simpleName.orEmpty()

private val feedScreen = screenDefinition(Feed, FeedState.serializer(), FeedEvent.serializer()) {
    initialState { FeedState() }
    reducer { state, event ->
        when (event) {
            is FeedEvent.Watch -> StateTransition(
                state,
                streams = listOf(
                    Topic.observe(
                        event.topic, event.key,
                        if (event.always) StreamActivity.WHILE_ALIVE else StreamActivity.WHILE_VISIBLE,
                    ),
                ),
            )
            FeedEvent.Stop -> StateTransition(state, streams = listOf(StreamCommand.Stop("feed")))
            FeedEvent.Tap -> StateTransition(state.copy(log = state.log + "tap"))
            is FeedEvent.Value -> StateTransition(state.copy(log = state.log + event.value))
            is FeedEvent.Failed -> StateTransition(state.copy(failure = event.reason))
            FeedEvent.Done -> StateTransition(state.copy(completed = true))
            // What a model-emitted event leads to must stay within what the model may do.
            FeedEvent.Ask -> StateTransition(state, streams = listOf(Topic.observe("model", "model")))
        }
    }
    onStream(Topic) {
        when (it) {
            is StreamUpdate.Value -> FeedEvent.Value(it.value)
            is StreamUpdate.Failed -> FeedEvent.Failed(reason(it.error))
            StreamUpdate.Completed -> FeedEvent.Done
        }
    }
}

private fun source(
    access: AccessRequirement = AccessRequirement.None,
    retry: RetryPolicy = RetryPolicy.None,
) = FakeStream(
    CapabilityDescriptor(Topic, "A feed", SideEffect.READ_ONLY, access, timeout = 5.seconds, retry = retry),
)

private fun ADARConfigBuilder.feed(stream: FakeStream<String, String>) {
    startDestination = Feed()
    registerScreen(feedScreen)
    registerScreen(listScreen(Other))
    registerStream(stream)
}

class StreamTest {
    private val stream = source()

    @Test
    fun valuesReachTheReducerUntilStopped() = runADARTest({ feed(stream) }) {
        val screen = screen(feedScreen)
        screen.lifecycle(ScreenLifecycle.APPEAR)
        screen.send(FeedEvent.Watch("a"))
        screen.send(FeedEvent.Watch("a"))
        runCurrent()
        assertEquals(1, stream.openCount)
        stream.emit("one")
        runCurrent()
        stream.emit("two")
        runCurrent()
        assertEquals(listOf("one", "two"), screen.currentState.log)

        screen.send(FeedEvent.Watch("b"))
        runCurrent()
        assertEquals("b", stream.lastInput)
        assertEquals(2, stream.openCount)

        screen.send(FeedEvent.Stop)
        runCurrent()
        assertFalse(stream.isOpen)
        assertEquals(null, screen.currentState.failure)
        assertEquals(
            listOf(StreamStopReason.REPLACED, StreamStopReason.STOPPED),
            telemetry.filterIsInstance<TelemetryEvent.StreamStopped>().map { it.reason },
        )
    }

    @Test
    fun aFastSourceIsConflatedAndDoesNotDelayTheUser() = runADARTest({ feed(stream) }) {
        val screen = screen(feedScreen)
        screen.lifecycle(ScreenLifecycle.APPEAR)
        screen.send(FeedEvent.Watch("a"))
        runCurrent()
        repeat(10_000) { stream.emit("v$it") }
        screen.send(FeedEvent.Tap)
        runCurrent()
        val log = screen.currentState.log
        assertTrue(log.size <= 3, "delivered ${log.size} entries")
        assertTrue("tap" in log)
        assertEquals("v9999", log.last { it != "tap" })
    }

    @Test
    fun theLastValueArrivesBeforeTheEndAndTheKeyIsFreed() = runADARTest({ feed(stream) }) {
        val screen = screen(feedScreen)
        screen.lifecycle(ScreenLifecycle.APPEAR)
        screen.send(FeedEvent.Watch("a"))
        runCurrent()
        stream.emit("last")
        stream.complete()
        runCurrent()
        assertEquals(listOf("last"), screen.currentState.log)
        assertTrue(screen.currentState.completed)

        screen.send(FeedEvent.Watch("a"))
        runCurrent()
        assertEquals(2, stream.openCount)
        stream.fail(ADARError.CapabilityExecutionFailed(Topic.id, "gone", false))
        runCurrent()
        assertEquals("CapabilityExecutionFailed", screen.currentState.failure)
        assertFalse(stream.isOpen)
    }

    @Test
    fun hidingAndTheBackgroundPauseOnlyVisibleStreams() = runADARTest({ feed(stream) }) {
        val screen = screen(feedScreen)
        screen.send(FeedEvent.Watch("a"))
        runCurrent()
        assertFalse(stream.isOpen, "opened before the screen appeared")
        screen.lifecycle(ScreenLifecycle.APPEAR)
        runCurrent()
        assertTrue(stream.isOpen)
        screen.lifecycle(ScreenLifecycle.DISAPPEAR)
        runCurrent()
        assertFalse(stream.isOpen)
        screen.lifecycle(ScreenLifecycle.APPEAR)
        runCurrent()
        (runtime as io.github.achakri.adar.runtime.internal.DefaultADARRuntime).postLifecycle(AppLifecycle.BACKGROUND)
        runCurrent()
        assertFalse(stream.isOpen)
        (runtime as io.github.achakri.adar.runtime.internal.DefaultADARRuntime).postLifecycle(AppLifecycle.FOREGROUND)
        runCurrent()
        assertTrue(stream.isOpen)

        screen.send(FeedEvent.Watch("b", always = true))
        screen.lifecycle(ScreenLifecycle.DISAPPEAR)
        runCurrent()
        assertTrue(stream.isOpen, "a WHILE_ALIVE stream was paused")
    }

    @Test
    fun closingTheScreenClosesItsStreamsSilently() = runADARTest({ feed(stream) }) {
        runtime.navigate(Feed())
        runCurrent()
        val screen = screen(feedScreen)
        screen.send(FeedEvent.Watch("a", always = true))
        runCurrent()
        assertTrue(stream.isOpen)
        runtime.navigate(NavigationRequest.Pop)
        runCurrent()
        assertFalse(stream.isOpen)
        assertEquals(null, screen.currentState.failure)
    }

    @Test
    fun silenceTimesOutAndRetryableFailuresReopen() {
        val flaky = source(retry = RetryPolicy(maxAttempts = 2))
        runADARTest({ feed(flaky) }) {
            val screen = screen(feedScreen)
            screen.lifecycle(ScreenLifecycle.APPEAR)
            screen.send(FeedEvent.Watch("a"))
            awaitIdle()
            assertEquals(2, flaky.openCount)
            assertEquals("ExecutionTimeout", screen.currentState.failure)
        }
    }

    @Test
    fun streamsAreLimited() = runADARTest({
        feed(stream)
        limits = RuntimeLimits(maxActiveStreams = 1)
    }) {
        val screen = screen(feedScreen)
        screen.lifecycle(ScreenLifecycle.APPEAR)
        screen.send(FeedEvent.Watch("a", key = "one"))
        screen.send(FeedEvent.Watch("b", key = "two"))
        runCurrent()
        assertEquals(1, stream.openCount)
        assertEquals("CapabilityExecutionFailed", screen.currentState.failure)
    }

    @Test
    fun theSessionIsCheckedAtStartOnChangeAndAtExpiry() {
        val guarded = source(access = AccessRequirement(permissions = setOf("feed.read")))
        runADARTest({ feed(guarded) }) {
            fun signedIn(epoch: Long, permissions: Set<String>, expires: Long? = null) =
                ADARSession.Authenticated(epoch, "user", permissions, 0, expires)

            val anonymous = screen(feedScreen)
            anonymous.lifecycle(ScreenLifecycle.APPEAR)
            anonymous.send(FeedEvent.Watch("a"))
            runCurrent()
            assertEquals(0, guarded.openCount)
            assertEquals(DenialReason.NOT_AUTHENTICATED.name, anonymous.currentState.failure)

            session.value = signedIn(1, setOf("feed.read"))
            runCurrent()
            anonymous.send(FeedEvent.Watch("a"))
            runCurrent()
            assertTrue(guarded.isOpen)
            session.value = signedIn(2, setOf("feed.read"))
            runCurrent()
            assertTrue(guarded.isOpen, "a refreshed session with the same rights ended the stream")
            session.value = signedIn(3, emptySet())
            runCurrent()
            assertFalse(guarded.isOpen)
            assertEquals(DenialReason.MISSING_PERMISSION.name, anonymous.currentState.failure)

            session.value = signedIn(4, setOf("feed.read"), expires = testScope.testScheduler.currentTime + 1_000)
            runCurrent()
            anonymous.send(FeedEvent.Watch("b"))
            runCurrent()
            guarded.emit("before")
            runCurrent()
            testScope.testScheduler.advanceTimeBy(1_001)
            runCurrent()
            assertFalse(guarded.isOpen, "still open after the session expired")
            assertEquals(DenialReason.SESSION_INVALID.name, anonymous.currentState.failure)
        }
    }

    @Test
    fun aModelCannotStartAStreamThroughAnEventItMaySend() {
        val emitting = object : ExecutionStrategy {
            override val kind = StrategyKind.LOCAL_AGENT
            override suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult =
                ExecutionResult.Proposal(
                    listOf(
                        ADARCommand.EmitScreenEvent(
                            context.screen!!.instanceId, "feed.ask", ADARProtocol.json.parseToJsonElement("{}"),
                        ),
                    ),
                    null,
                )
        }
        val screen = screenDefinition(Feed, FeedState.serializer(), FeedEvent.serializer()) {
            initialState { FeedState() }
            reducer { state, event ->
                when (event) {
                    FeedEvent.Ask -> StateTransition(state, streams = listOf(Topic.observe("model", "model")))
                    is FeedEvent.Failed -> StateTransition(
                        state.copy(failure = event.reason),
                        // A retry in answer to the refusal must not succeed either. Only once: it would loop.
                        streams = if (state.failure == null) listOf(Topic.observe("again", "model")) else emptyList(),
                    )
                    else -> StateTransition(state)
                }
            }
            onStream(Topic) { if (it is StreamUpdate.Failed) FeedEvent.Failed(reason(it.error)) else null }
            classify { if (it is FeedEvent.Tap) EventClass.Intent() else EventClass.Deterministic }
            agentEvents(FeedEvent.Ask.serializer())
        }
        runADARTest({
            startDestination = Feed()
            registerScreen(screen)
            registerStream(stream)
            strategies { listOf(emitting) }
        }) {
            val handle = screen(screen)
            handle.lifecycle(ScreenLifecycle.APPEAR)
            handle.send(FeedEvent.Tap)
            awaitIdle()
            assertEquals(0, stream.openCount)
            assertEquals(DenialReason.AGENT_NOT_ALLOWED.name, handle.currentState.failure)
        }
    }

    @Test
    fun aRecordedSessionReplaysWithValuesBetweenTaps() {
        val recorder = InMemoryRecorder()
        runADARTest({
            feed(stream)
            recorder(recorder, DataClassification.PERSONAL)
        }) {
            val screen = screen(feedScreen)
            screen.lifecycle(ScreenLifecycle.APPEAR)
            screen.send(FeedEvent.Watch("a"))
            runCurrent()
            stream.emit("one")
            runCurrent()
            screen.send(FeedEvent.Tap)
            runCurrent()
            stream.emit("two")
            runCurrent()
            stream.complete()
            runCurrent()
        }
        val replayed = Replay(parseRecording(recorder.entries.toJsonLines()), DataClassification.PERSONAL)
        val unused = source()
        runADARTest({
            feed(unused)
            replayed.install(this)
        }) {
            val screen = screen(feedScreen)
            val report = replayed.run(this)
            assertEquals(emptyList(), report.mismatches)
            assertEquals(listOf("one", "tap", "two"), screen.currentState.log)
            assertEquals(0, unused.openCount)
        }
    }

    @Test
    fun streamValuesAreRedactedAndNeverReachTelemetry() {
        val recorder = InMemoryRecorder()
        runADARTest({
            feed(stream)
            recorder(recorder)
        }) {
            val screen = screen(feedScreen)
            screen.lifecycle(ScreenLifecycle.APPEAR)
            screen.send(FeedEvent.Watch("private@example.com"))
            runCurrent()
            stream.emit("secret@example.com")
            runCurrent()
            stream.fail(ADARError.SchemaValidationFailed(Topic.id, "bad row secret@example.com"))
            runCurrent()
            assertTrue(recorder.entries.any { it is RecordedEntry.StreamValue })
            assertFalse("example.com" in recorder.entries.toJsonLines(), recorder.entries.toJsonLines())
            assertFalse(telemetry.any { "example.com" in it.toString() })
        }
    }

    @Test
    fun registrationRefusesAnythingButAHiddenRead() {
        fun create(descriptor: CapabilityDescriptor<String, String>) = ADAR.create {
            applicationId = "test"
            startDestination = Feed()
            registerScreen(feedScreen)
            registerStream(FakeStream(descriptor))
        }
        assertFailsWith<IllegalStateException> {
            create(CapabilityDescriptor(Topic, "writes", SideEffect.REVERSIBLE))
        }
        assertFailsWith<IllegalStateException> {
            create(CapabilityDescriptor(Topic, "open", SideEffect.READ_ONLY, agentExposure = AgentExposure.PROPOSABLE))
        }
    }
}
