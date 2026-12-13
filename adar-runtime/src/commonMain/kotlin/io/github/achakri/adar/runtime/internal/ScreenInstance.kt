@file:OptIn(InternalADARApi::class, ExperimentalADARLoop::class)

package io.github.achakri.adar.runtime.internal

import kotlinx.serialization.json.JsonElement
import io.github.achakri.adar.contracts.ExperimentalADARLoop
import io.github.achakri.adar.runtime.AgentActivity
import io.github.achakri.adar.runtime.AgentLoopLimits
import io.github.achakri.adar.runtime.AgentLoopOutcome
import io.github.achakri.adar.runtime.LoopEndReason
import kotlinx.coroutines.withTimeoutOrNull
import io.github.achakri.adar.contracts.StepStatus
import io.github.achakri.adar.capabilities.AgentResultView
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.elementDescriptors
import io.github.achakri.adar.observability.RecordedEntry
import io.github.achakri.adar.capabilities.CommandOrigin
import io.github.achakri.adar.contracts.ADARContext
import io.github.achakri.adar.contracts.ApplicationContext
import io.github.achakri.adar.contracts.Destination
import io.github.achakri.adar.contracts.EventClass
import io.github.achakri.adar.contracts.ExecutionResult
import io.github.achakri.adar.contracts.InteractionContext
import io.github.achakri.adar.contracts.InteractionStep
import io.github.achakri.adar.contracts.NavigationContext
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.SchemaRef
import io.github.achakri.adar.contracts.ScreenContext
import io.github.achakri.adar.contracts.StrategyKind
import io.github.achakri.adar.contracts.StreamUpdate
import io.github.achakri.adar.security.PolicyEngine
import io.github.achakri.adar.navigation.NavigationOrigin
import kotlinx.serialization.KSerializer
import io.github.achakri.adar.contracts.ADARAppEffect
import io.github.achakri.adar.contracts.ADARBuiltInEffect
import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADAREventTypes
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.ADARStateUpdate
import io.github.achakri.adar.contracts.CancellationScope
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.EventSource
import io.github.achakri.adar.contracts.InternalADARApi
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.UpdateSource
import io.github.achakri.adar.observability.TelemetryEvent
import io.github.achakri.adar.runtime.ADARScreen
import io.github.achakri.adar.runtime.ScreenDefinition
import io.github.achakri.adar.state.CommitResult
import io.github.achakri.adar.state.ScreenStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.TimeSource

internal sealed interface LaneMessage {
    class Event(val envelope: ADAREventEnvelope, val decoded: Any?) : LaneMessage
    class Result(val token: Long, val result: CapabilityResult<Any?>) : LaneMessage
    class Proposed(val interaction: Long, val outcome: StrategyOutcome, val millis: Long = 0) : LaneMessage

    /** A model call ran past the loop's active time budget and was cancelled. */
    class LoopTimedOut(val interaction: Long) : LaneMessage

    /** The app went to the background: stop thinking. */
    data object StopInteractions : LaneMessage
    class Cancel(val correlationId: String) : LaneMessage
    class Effect(val effect: ADARAppEffect) : LaneMessage

    /** A producer left something in its slot. */
    class StreamReady(val key: String, val generation: Long) : LaneMessage
    class StreamRefused(
        val streamId: String,
        val correlationId: String,
        val origin: CommandOrigin,
        val error: ADARError,
    ) : LaneMessage

    data object StreamsReauthorize : LaneMessage

    /** The app went to the background or came back. */
    data object StreamsReconcile : LaneMessage

    /** The outcome of side-effecting work owned by the OperationManager. */
    class Outcome(val request: CommandRequest, val result: CapabilityResult<Any?>) : LaneMessage
}

private class Pending(
    val correlationId: String,
    val capabilityId: String,
    val supersedeKey: String?,
    val interaction: Long?,
    val origin: CommandOrigin,
    val keyScope: String,
    var job: Job? = null,
)

/** One intent being worked on. Owned by the lane. */
private class Interaction<E>(
    val id: Long,
    val event: E,
    val trigger: ADAREventEnvelope,
    val intent: EventClass.Intent,
    val startedAt: Long,
) {
    var kind: StrategyKind = StrategyKind.DETERMINISTIC
    var step = 0

    /** Model time, plus the time of read-only calls. Time that may be spent waiting for the user is left out. */
    var activeMillis = 0L
    var dispatchedAt = 0L
    var stepReadOnly = true

    /** How often each call (capability and arguments) has been proposed in this interaction. */
    val calls = HashMap<String, Int>()

    /** Proposals so far that changed, or asked to change, something. */
    var mutations = 0

    /** A result with free text has been shown to the model, so nothing is skipped on the user's behalf. */
    var tainted = false
    var failuresInARow = 0
    var financialAsked = 0
    val history = mutableListOf<InteractionStep>()
    val awaiting = mutableListOf<String>()
    var job: Job? = null
}

/** What the lane needs from the runtime to handle intents. */
internal class IntentServices(
    val runner: InteractionRunner,
    val loop: AgentLoopLimits,
    /** Loop limits were configured: what a model proposes is limited and confirmed per step (ADR-0024). */
    val loopMode: Boolean = false,
    /** Used instead of [loop] when the loop runs on the device's own model. */
    val localLoop: AgentLoopLimits? = null,
    val surroundings: () -> Pair<ApplicationContext, NavigationContext>,
    /** Null when a proposal may navigate to the destination. */
    val checkDestination: (Destination) -> ADARError?,
)

/**
 * One back-stack entry's screen: a FIFO lane that is the single writer of its state.
 * Everything that touches [pending] or the store happens on that lane.
 */
internal class ScreenInstance<P, S : ADARScreenState, E : ADARScreenEvent>(
    val instanceId: String,
    val definition: ScreenDefinition<P, S, E>,
    initial: S,
    private val scope: CoroutineScope,
    val mainScope: CoroutineScope,
    private val environment: Environment,
    private val executor: ExecutionManager,
    private val operations: OperationManager,
    /** Who this screen was created for; its commands never run for a different user. */
    private val owner: String?,
    private val intents: IntentServices,
    private val recorder: Recorder,
    private val navigate: (ADARCommand.Navigate, correlationId: String, originInstanceId: String, NavigationOrigin) -> Unit,
    streamCatalog: StreamCatalog,
    policy: PolicyEngine,
    background: () -> Boolean,
    dedupWindow: Int,
) {
    val store = ScreenStateStore(instanceId, definition.screenId, initial, definition.validator)
    val state = MutableStateFlow(initial)

    /** What a running agent loop is doing; null when none is. Written only on the lane. */
    val agentActivity = MutableStateFlow<AgentActivity?>(null)
    val effects = Channel<ADARAppEffect>(capacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val inbox = Channel<LaneMessage>(Channel.UNLIMITED)
    private val seen = LruSet(dedupWindow)
    private val pending = LinkedHashMap<Long, Pending>()
    private var nextToken = 0L
    private var deliveries = 0L
    private var interaction: Interaction<E>? = null
    private var nextInteraction = 0L

    init {
        // Instances are created one at a time on the app lane, so this order identifies them in a replay.
        recorder.record { RecordedEntry.Screen(this@ScreenInstance.instanceId, definition.screenId) }
    }

    private val active = MutableStateFlow(true)
    val isActive: Boolean get() = active.value

    val handle: ADARScreen<S, E> = ADARScreen(this)

    private val streams = ScreenStreams(
        streamCatalog, policy, environment, scope, owner, background,
        post = { inbox.trySend(it) },
        sink = { streamId, correlationId, origin, update -> streamed(streamCatalog, streamId, correlationId, origin, update) },
    )

    init {
        scope.launch {
            for (message in inbox) process(message)
        }
    }

    // ---- entry points (any thread) ----

    fun send(event: E, correlationId: String?): String {
        val correlation = correlationId ?: environment.ids.next()
        val payload = ADARProtocol.json.encodeToJsonElement(definition.eventSerializer, event)
        val type = ((payload as? JsonObject)?.get("type") as? JsonPrimitive)?.content
        checkNotNull(type) { "Events of '${definition.screenId}' must be a @Serializable sealed class" }
        post(envelope(correlation, EventSource.USER_INTERACTION, type, payload, definition.eventSchemaVersion), event)
        return correlation
    }

    fun lifecycle(phase: ScreenLifecycle) {
        val payload = ADARProtocol.json.encodeToJsonElement(ScreenLifecycle.serializer(), phase)
        post(envelope(environment.ids.next(), EventSource.LIFECYCLE, ADAREventTypes.SCREEN_LIFECYCLE, payload, 1), null)
    }

    fun post(envelope: ADAREventEnvelope, decoded: Any?) {
        if (inbox.trySend(LaneMessage.Event(envelope, decoded)).isFailure) {
            reject(envelope, ADARError.UnsupportedEvent(envelope.eventType, instanceId))
        }
    }

    fun cancel(correlationId: String) {
        inbox.trySend(LaneMessage.Cancel(correlationId))
    }

    fun appMoved() {
        inbox.trySend(LaneMessage.StreamsReconcile)
    }

    fun sessionChanged() {
        inbox.trySend(LaneMessage.StreamsReauthorize)
    }

    fun stopInteractions() {
        inbox.trySend(LaneMessage.StopInteractions)
    }

    fun postEffect(effect: ADARAppEffect) {
        inbox.trySend(LaneMessage.Effect(effect))
    }

    /** Cancels this screen's read-only work. Called by the app lane. */
    fun dispose() {
        active.value = false
        inbox.close()
        streams.dispose()
        scope.cancel()
        mainScope.cancel()
        effects.close()
    }

    // ---- lane ----

    private fun process(message: LaneMessage) {
        if (!isActive) return
        when (message) {
            is LaneMessage.Event -> handle(message)
            is LaneMessage.Result -> {
                // A missing token means the work was superseded or cancelled: drop the result.
                val work = pending.remove(message.token) ?: return
                deliver(work.capabilityId, work.correlationId, work.interaction, work.origin, work.keyScope, message.result)
            }
            is LaneMessage.Proposed -> proposed(message)
            is LaneMessage.LoopTimedOut -> interaction?.takeIf { it.id == message.interaction }
                ?.let { complete(it, LoopEndReason.TIME_LIMIT) }
            LaneMessage.StopInteractions -> abandonInteraction(LoopEndReason.BACKGROUNDED)
            is LaneMessage.Cancel -> cancelWork(message.correlationId)
            is LaneMessage.Effect -> {
                if (message.effect is ADARBuiltInEffect.ConfirmationRequired) {
                    interaction?.takeIf { it.kind != StrategyKind.DETERMINISTIC }?.let { activity(it, AgentActivity.Phase.AWAITING_CONFIRMATION) }
                }
                effects.trySend(message.effect)
            }
            is LaneMessage.StreamReady -> streams.drain(message.key, message.generation)
            is LaneMessage.StreamRefused -> streams.refused(message)
            LaneMessage.StreamsReauthorize -> streams.reauthorize()
            LaneMessage.StreamsReconcile -> streams.reconcile()
            is LaneMessage.Outcome -> deliver(
                message.request.command.capabilityId, message.request.correlationId,
                message.request.interaction, message.request.origin, message.request.keyScope, message.result,
            )
        }
    }

    /**
     * The envelope in the current schema, or null when it cannot be. Done before anything else looks
     * at the payload, so redaction, recording and models only ever see the current shape.
     */
    private fun current(envelope: ADAREventEnvelope): ADAREventEnvelope? {
        val version = definition.eventSchemaVersion
        if (envelope.schemaVersion == version) return envelope
        fun type(payload: JsonElement?) = ((payload as? JsonObject)?.get("type") as? JsonPrimitive)?.content
        if (type(envelope.payload) != envelope.eventType) return null
        val upgraded = definition.eventMigration?.upgraded(envelope.schemaVersion, version, envelope.payload)
        val renamed = type(upgraded) ?: return null
        return envelope.copy(eventType = renamed, payload = upgraded!!, schemaVersion = version)
    }

    private fun handle(message: LaneMessage.Event) {
        var envelope = message.envelope
        if (!seen.add(envelope.eventId)) return
        if (envelope.eventType == ADAREventTypes.SCREEN_LIFECYCLE) {
            val phase = decode(envelope) {
                ADARProtocol.json.decodeFromJsonElement(ScreenLifecycle.serializer(), envelope.payload)
            } ?: return
            accepted(envelope)
            streams.setVisible(phase == ScreenLifecycle.APPEAR)
            val event = guarded(envelope.correlationId) { definition.lifecycleMapper?.invoke(phase) }
            if (event != null) apply(event, envelope.correlationId, UpdateSource.EVENT)
            // After the reducer, so a stream it just stopped is not reopened.
            streams.reconcile()
            return
        }
        envelope = current(envelope) ?: return reject(
            envelope,
            ADARError.SchemaValidationFailed(definition.screenId, "event schema version mismatch"),
        )
        @Suppress("UNCHECKED_CAST")
        val event: E = (message.decoded as E?) ?: decode(envelope) {
            val type = ((envelope.payload as? JsonObject)?.get("type") as? JsonPrimitive)?.content
            require(type == envelope.eventType) { "eventType does not match payload" }
            ADARProtocol.json.decodeFromJsonElement(definition.eventSerializer, envelope.payload)
        } ?: return
        accepted(envelope)
        apply(event, envelope.correlationId, UpdateSource.EVENT)
        // Only events from outside can be intents, so results and proposals can never loop.
        val classifier = definition.classifier ?: return
        val intent = guarded(envelope.correlationId) { classifier(event) } as? EventClass.Intent ?: return
        interaction?.let { old ->
            old.job?.cancel()
            ended(old, LoopEndReason.SUPERSEDED)
        }
        val next = Interaction(nextInteraction++, event, envelope, intent, environment.clock.nowMillis())
        interaction = next
        think(next)
    }

    private fun encode(state: S) = ADARProtocol.json.encodeToJsonElement(definition.stateSerializer, state)

    // ---- intents ----

    private fun think(current: Interaction<E>) {
        val context = guarded(current.trigger.correlationId) { context(current) } ?: return
        activity(current, AgentActivity.Phase.THINKING)
        val trigger = current.trigger
        current.job = scope.launch {
            val started = environment.clock.nowMillis()
            val outcome = if (current.step == 0) {
                intents.runner.run(trigger, context, current.intent)
            } else {
                // A follow-up model call may not outlast what is left of the active time budget.
                val left = (limits(current).activeBudget.inWholeMilliseconds - current.activeMillis).coerceAtLeast(1)
                withTimeoutOrNull(left) { intents.runner.attempt(current.kind, trigger, context) }
            }
            if (outcome == null) {
                inbox.trySend(LaneMessage.LoopTimedOut(current.id))
            } else {
                inbox.trySend(LaneMessage.Proposed(current.id, outcome, environment.clock.nowMillis() - started))
            }
        }
    }

    private fun context(current: Interaction<E>): ADARContext {
        val (application, navigation) = intents.surroundings()
        val snapshot = store.snapshot.value
        return ADARContext(
            application,
            navigation,
            ScreenContext(
                instanceId, definition.screenId, snapshot.revision,
                ADARProtocol.json.encodeToJsonElement(definition.stateSerializer, snapshot.state),
                definition.stateSerializer.descriptor,
                definition.agentEvents.map { SchemaRef(it.key, it.value) },
            ),
            InteractionContext(
                current.trigger.correlationId, current.trigger, definition.eventSerializer.descriptor,
                current.step, current.history.toList(), intents.loopMode,
            ),
        )
    }

    private fun proposed(message: LaneMessage.Proposed) {
        val current = interaction?.takeIf { it.id == message.interaction } ?: return
        // In a loop the provider is chosen once, at the first answer. A hybrid strategy that escalated keeps the
        // model that answered, so a later step cannot hand the conversation to a different one (decision 8).
        if (!intents.loopMode || current.step == 0) {
            val answered = (message.outcome.result as? ExecutionResult.Proposal)?.decision?.strategy
            current.kind = if (intents.loopMode && message.outcome.kind == StrategyKind.HYBRID_AGENT && answered != null) {
                answered
            } else {
                message.outcome.kind
            }
        }
        current.activeMillis += message.millis
        val correlationId = current.trigger.correlationId
        recorder.record {
            val commands = (message.outcome.result as? ExecutionResult.Proposal)?.commands
            RecordedEntry.Decision(
                correlationId,
                message.outcome.kind,
                commands?.map { command(it, definition.eventSerializer.descriptor) },
            )
        }
        // Rules are application code; anything else is untrusted and checked again here.
        val trusted = current.kind == StrategyKind.DETERMINISTIC
        val commands = when (val result = message.outcome.result) {
            is ExecutionResult.Failed -> return fail(current, result.error, LoopEndReason.MODEL_ERROR)
            is ExecutionResult.Proposal -> result.commands
        }
        val financial = commands.count {
            it is ADARCommand.Invoke && executor.sideEffectOf(it.capabilityId) == SideEffect.FINANCIAL_OR_IRREVERSIBLE
        }
        // A model gets to ask for one payment per intent, so the user is never shown a row of look-alikes.
        if (!trusted && (!acceptable(current, commands) || current.financialAsked + financial > 1)) {
            val error = ADARError.InvalidModelOutput(null, listOf("proposal refused by the runtime"))
            environment.record { TelemetryEvent.ExecutionFailed(it, correlationId, error) }
            return fail(current, error, LoopEndReason.PROPOSAL_REFUSED)
        }
        if (!trusted && intents.loopMode && current.mutations >= limits(current).maxMutatingSteps && commands.any {
                it is ADARCommand.Invoke && executor.sideEffectOf(it.capabilityId) != SideEffect.READ_ONLY
            }
        ) {
            val error = ADARError.InvalidModelOutput(null, listOf("too many changes in one loop"))
            environment.record { TelemetryEvent.ExecutionFailed(it, correlationId, error) }
            return fail(current, error, LoopEndReason.MUTATION_LIMIT)
        }
        if (!trusted && repeats(current, commands)) {
            val error = ADARError.InvalidModelOutput(null, listOf("repeated call refused by the runtime"))
            environment.record { TelemetryEvent.ExecutionFailed(it, correlationId, error) }
            return fail(current, error, LoopEndReason.REPEAT_LIMIT)
        }
        current.financialAsked += financial
        current.stepReadOnly = commands.none { it is ADARCommand.Invoke && executor.sideEffectOf(it.capabilityId) != SideEffect.READ_ONLY }
        if (!current.stepReadOnly) current.mutations++
        val origin = if (trusted) CommandOrigin.REDUCER else CommandOrigin.AGENT
        commands.forEachIndexed { position, command ->
            val index = current.step * 10 + position
            when (command) {
                is ADARCommand.Invoke -> {
                    current.awaiting += command.capabilityId
                    // A proposal does not get to pick idempotency or supersede keys.
                    val clean = if (trusted) command else command.copy(idempotencyKey = null, supersedeKey = null)
                    invoke(clean, correlationId, index, origin, current.id, agentTainted = current.tainted)
                }
                is ADARCommand.Navigate -> navigate(
                    command, correlationId, instanceId,
                    if (trusted) NavigationOrigin.REDUCER else NavigationOrigin.AGENT,
                )
                is ADARCommand.EmitScreenEvent -> {
                    val event = decodeEmitted(command)
                    // Whatever the reducer does in response stays within what the proposer may do.
                    if (event != null) apply(event, correlationId, UpdateSource.AGENT_PROPOSAL, origin)
                }
            }
        }
        current.dispatchedAt = environment.clock.nowMillis()
        if (current.awaiting.isNotEmpty()) activity(current, AgentActivity.Phase.RUNNING)
        if (current.awaiting.isEmpty()) {
            complete(current, if (intents.loopMode && commands.any { it is ADARCommand.Navigate }) LoopEndReason.NAVIGATED else LoopEndReason.DONE)
        }
    }

    /**
     * Whether the proposal asks for a call more often than allowed: a read-only call this many times, or
     * a change a second time. Counted only for proposals that go ahead, so a refused one leaves no trace.
     */
    private fun repeats(current: Interaction<E>, commands: List<ADARCommand>): Boolean {
        val counts = HashMap(current.calls)
        for (command in commands) {
            if (command !is ADARCommand.Invoke) continue
            val fingerprint = executor.fingerprint(command) ?: continue
            val limit = if (executor.sideEffectOf(command.capabilityId) == SideEffect.READ_ONLY) {
                limits(current).maxIdenticalReadCalls
            } else {
                1
            }
            val seen = counts[fingerprint] ?: 0
            if (seen >= limit) return true
            counts[fingerprint] = seen + 1
        }
        current.calls.putAll(counts)
        return false
    }

    /** All or nothing. */
    private fun acceptable(current: Interaction<E>, commands: List<ADARCommand>): Boolean =
        commands.size <= maxActions(current) && withinMutations(commands) && navigatesAlone(commands) &&
        commands.all { command ->
        when (command) {
            is ADARCommand.Invoke -> executor.isProposable(command)
            is ADARCommand.Navigate -> {
                val request = command.request
                request is NavigationRequest.Push && intents.checkDestination(request.destination) == null
            }
            is ADARCommand.EmitScreenEvent -> command.instanceId == instanceId &&
                command.eventType in definition.agentEvents && decodeEmitted(command) != null
        }
    }

    /** The limits of this interaction: the device's own when its model is the one answering. */
    private fun limits(current: Interaction<E>): AgentLoopLimits =
        if (current.kind == StrategyKind.LOCAL_AGENT) intents.localLoop ?: intents.loop else intents.loop

    private fun maxActions(current: Interaction<E>): Int = if (intents.loopMode) limits(current).maxActionsPerStep else 3

    private fun activity(current: Interaction<E>, phase: AgentActivity.Phase) {
        if (!intents.loopMode) return
        agentActivity.value = AgentActivity(current.trigger.correlationId, current.step + 1, limits(current).maxSteps, phase)
    }

    /** In a loop, opening a screen ends it, so it must be the only action (ADR-0024, decision 9). */
    private fun navigatesAlone(commands: List<ADARCommand>): Boolean =
        !intents.loopMode || commands.none { it is ADARCommand.Navigate } || commands.size == 1

    /** In a loop, at most one action of a proposal may change anything. */
    private fun withinMutations(commands: List<ADARCommand>): Boolean = !intents.loopMode ||
        commands.count { it is ADARCommand.Invoke && executor.sideEffectOf(it.capabilityId) != SideEffect.READ_ONLY } <= 1

    private fun decodeEmitted(command: ADARCommand.EmitScreenEvent): E? = try {
        val payload = command.payload as? JsonObject
        val withType = payload?.let { JsonObject(mapOf("type" to JsonPrimitive(command.eventType)) + it) }
        withType?.takeIf { (it["type"] as? JsonPrimitive)?.content == command.eventType }
            ?.let { ADARProtocol.json.decodeFromJsonElement(definition.eventSerializer, it) }
    } catch (e: IllegalArgumentException) { // includes SerializationException
        null
    }

    /** After the first step, work has already happened, so the interaction simply ends. */
    private fun fail(current: Interaction<E>, error: ADARError, reason: LoopEndReason) {
        if (current.step > 0) return complete(current, reason)
        interaction = null
        agentActivity.value = null
        ended(current, reason)
        val event = finished(current, reason) { definition.intentFallback?.invoke(current.event, error) }
        if (event != null) apply(event, current.trigger.correlationId, UpdateSource.EVENT)
    }

    /** Tells telemetry how a model-driven interaction ended. Rules never form a loop, so they are not reported. */
    private fun ended(current: Interaction<E>, reason: LoopEndReason) {
        if (current.kind == StrategyKind.DETERMINISTIC) return
        // Nothing the loop asked is left waiting for an answer, and an old answer can no longer start work.
        operations.cancel(current.trigger.correlationId, onlyModelProposed = true)
        recorder.record { RecordedEntry.LoopEnded(current.trigger.correlationId, reason.name, current.step + 1) }
        environment.record {
            TelemetryEvent.AgentLoopEnded(it, current.trigger.correlationId, reason.name, current.step + 1, current.mutations)
        }
    }

    /** What the screen says about how an interaction ended: its loop hook for model-driven ones, else the old hooks. */
    private fun finished(current: Interaction<E>, reason: LoopEndReason, otherwise: () -> E?): E? {
        val hook = definition.agentLoopEnded
        return guarded(current.trigger.correlationId) {
            if (hook != null && current.kind != StrategyKind.DETERMINISTIC) {
                hook(current.event, AgentLoopOutcome(reason, current.step + 1, current.mutations))
            } else {
                otherwise()
            }
        }
    }

    private fun complete(current: Interaction<E>, reason: LoopEndReason = LoopEndReason.DONE) {
        interaction = null
        agentActivity.value = null
        ended(current, reason)
        val event = finished(current, reason) { definition.intentCompleted?.invoke(current.event) }
        if (event != null) apply(event, current.trigger.correlationId, UpdateSource.EVENT)
    }

    private fun abandonInteraction(reason: LoopEndReason) {
        val current = interaction ?: return
        current.job?.cancel()
        interaction = null
        agentActivity.value = null
        ended(current, reason)
        val correlationId = current.trigger.correlationId
        environment.record { TelemetryEvent.Cancelled(it, correlationId, CancellationScope.UI) }
        val error = ADARError.OperationCancelled(correlationId, CancellationScope.UI)
        val event = finished(current, reason) { definition.intentFallback?.invoke(current.event, error) }
        if (event != null) apply(event, correlationId, UpdateSource.EVENT)
    }

    private fun continueAfter(id: Long, capabilityId: String, result: CapabilityResult<Any?>) {
        val current = interaction?.takeIf { it.id == id } ?: return
        if (!current.awaiting.remove(capabilityId)) return
        val recorded = step(capabilityId, result, current.step)
        current.history += recorded
        if (recorded.resultSchema?.hasFreeText() == true) current.tainted = true
        if (recorded.status == StepStatus.OK) current.failuresInARow = 0 else current.failuresInARow++
        if (current.awaiting.isNotEmpty()) return
        val now = environment.clock.nowMillis()
        if (current.stepReadOnly) current.activeMillis += (now - current.dispatchedAt).coerceAtLeast(0)
        val limits = limits(current)
        when {
            current.kind == StrategyKind.DETERMINISTIC -> complete(current)
            current.history.any { it.step == current.step && it.status in USER_REFUSED } ->
                complete(current, LoopEndReason.USER_DECLINED)
            current.failuresInARow >= limits.maxConsecutiveFailures -> complete(current, LoopEndReason.FAILURE_LIMIT)
            current.step + 1 >= limits.maxSteps -> complete(current, LoopEndReason.STEP_LIMIT)
            current.activeMillis >= limits.activeBudget.inWholeMilliseconds ||
                now - current.startedAt >= limits.totalBudget.inWholeMilliseconds -> complete(current, LoopEndReason.TIME_LIMIT)
            else -> {
                current.step++
                think(current)
            }
        }
    }

    private fun step(capabilityId: String, result: CapabilityResult<Any?>, stepNumber: Int): InteractionStep {
        @Suppress("UNCHECKED_CAST")
        val serializer = executor.descriptorOf(capabilityId)?.key?.output as KSerializer<Any?>?
        return when (result) {
            is CapabilityResult.Success -> if (intents.loopMode) {
                // In a loop the model sees only what the capability's own view says, or nothing but "OK".
                @Suppress("UNCHECKED_CAST")
                val view = executor.descriptorOf(capabilityId)?.agentResult as AgentResultView<Any?, Any?>?
                val projected = view?.let {
                    try {
                        ADARProtocol.json.encodeToJsonElement(it.serializer, it.project(result.value))
                    } catch (e: Exception) {
                        null // A view that fails is no view.
                    }
                }
                InteractionStep(
                    capabilityId, true, projected, projected?.let { view?.serializer?.descriptor }, null, step = stepNumber,
                )
            } else {
                InteractionStep(
                    capabilityId, true,
                    serializer?.let { ADARProtocol.json.encodeToJsonElement(it, result.value) },
                    serializer?.descriptor, null, step = stepNumber,
                )
            }
            is CapabilityResult.Failure -> InteractionStep(
                capabilityId, false, null, null, result.error,
                step = stepNumber, status = statusOf(result.error), code = codeOf(result.error),
            )
        }
    }

    private fun statusOf(error: ADARError): StepStatus = when (error) {
        is ADARError.UnauthorizedOperation ->
            if (error.reason == DenialReason.CONFIRMATION_DECLINED) StepStatus.DECLINED else StepStatus.DENIED
        is ADARError.SchemaValidationFailed, is ADARError.InvalidModelOutput -> StepStatus.INVALID
        is ADARError.ExecutionTimeout -> StepStatus.TIMED_OUT
        // The only way a live loop sees this is a confirmation nobody answered in time.
        is ADARError.OperationCancelled -> StepStatus.CANCELLED
        else -> StepStatus.FAILED
    }

    /** Only names from fixed lists; never a message. */
    private fun codeOf(error: ADARError): String? = when (error) {
        is ADARError.UnauthorizedOperation -> error.reason.name
        is ADARError.CapabilityExecutionFailed -> error.code
        else -> null
    }

    private inline fun <T> decode(envelope: ADAREventEnvelope, block: () -> T): T? = try {
        block()
    } catch (e: IllegalArgumentException) { // includes SerializationException
        val error = ADARError.SchemaValidationFailed(definition.screenId, "event does not decode")
        reject(envelope, error)
        environment.programmingError("Undecodable event '${envelope.eventType}'", e)
        null
    }

    /** Runs application code; a throw is recorded and must not kill the lane. */
    private inline fun <T> guarded(correlationId: String, block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        val error = ADARError.SchemaValidationFailed(definition.screenId, "screen code threw ${e::class.simpleName}")
        environment.record { TelemetryEvent.ExecutionFailed(it, correlationId, error) }
        environment.programmingError("Screen '${definition.screenId}' threw", e)
        null
    }

    private fun apply(
        event: E,
        correlationId: String,
        source: UpdateSource,
        origin: CommandOrigin = CommandOrigin.REDUCER,
        keyScope: String = correlationId,
    ) {
        val started = TimeSource.Monotonic.markNow()
        val current = store.snapshot.value
        val transition = guarded(correlationId) { definition.reducer.reduce(current.state, event) } ?: return
        if (transition.state != current.state) {
            val update = ADARStateUpdate(
                environment.ids.next(), correlationId, instanceId,
                current.revision + 1, current.revision, transition.state, source,
            )
            val result = guarded(correlationId) { store.commit(update) } ?: return
            when (result) {
                is CommitResult.Rejected -> {
                    environment.record { TelemetryEvent.ExecutionFailed(it, correlationId, result.error) }
                    environment.programmingError("Reducer of '${definition.screenId}' produced a rejected state")
                    return
                }
                is CommitResult.Committed -> {
                    state.value = result.snapshot.state
                    recorder.record {
                        RecordedEntry.Commit(instanceId, result.snapshot.revision, hash(encode(result.snapshot.state)))
                    }
                    environment.record {
                        TelemetryEvent.StateCommitted(
                            it, correlationId, instanceId, definition.screenId, result.snapshot.revision,
                            source, started.elapsedNow().inWholeNanoseconds,
                        )
                    }
                }
            }
        }
        transition.effects.forEach { effects.trySend(it) }
        transition.streams.forEach { streams.apply(it, correlationId, origin) }
        transition.commands.forEachIndexed { index, command -> run(command, correlationId, index, origin, keyScope) }
    }

    private fun run(command: ADARCommand, correlationId: String, index: Int, origin: CommandOrigin, keyScope: String) {
        when (command) {
            is ADARCommand.Invoke -> invoke(command, correlationId, index, origin, null, keyScope)
            is ADARCommand.Navigate -> navigate(
                command, correlationId, instanceId,
                if (origin == CommandOrigin.AGENT) NavigationOrigin.AGENT else NavigationOrigin.REDUCER,
            )
            is ADARCommand.EmitScreenEvent -> {
                val error = ADARError.UnsupportedEvent(command.eventType, command.instanceId)
                environment.record { TelemetryEvent.ExecutionFailed(it, correlationId, error) }
            }
        }
    }

    private fun invoke(
        command: ADARCommand.Invoke,
        correlationId: String,
        index: Int,
        origin: CommandOrigin,
        interactionId: Long?,
        keyScope: String = correlationId,
        agentTainted: Boolean = false,
    ) {
        val session = environment.session()
        val request = CommandRequest(command, correlationId, index, session.epoch, origin, interactionId, keyScope, agentTainted)
        if (owner != null && owner != (session as? ADARSession.Authenticated)?.subjectRef) {
            val error = ADARError.UnauthorizedOperation(command.capabilityId, DenialReason.SESSION_INVALID)
            inbox.trySend(LaneMessage.Outcome(request, CapabilityResult.Failure(error)))
            return
        }
        val sideEffect = executor.sideEffectOf(command.capabilityId)
        if (sideEffect != null && sideEffect != SideEffect.READ_ONLY) {
            operations.submit(request, sideEffect, instanceId)
            return
        }
        command.supersedeKey?.let { key ->
            val stale = pending.filterValues { it.supersedeKey == key }.keys.toList()
            stale.forEach { token ->
                pending.remove(token)?.job?.cancel()
                val revision = store.snapshot.value.revision
                environment.record {
                    TelemetryEvent.ExecutionFailed(it, correlationId, ADARError.StaleStateUpdate(instanceId, revision, revision))
                }
            }
        }
        val token = nextToken++
        val work = Pending(correlationId, command.capabilityId, command.supersedeKey, interactionId, origin, keyScope)
        pending[token] = work
        // LAZY so the job is recorded before it can possibly finish.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            inbox.trySend(LaneMessage.Result(token, executor.execute(request, readControl())))
        }
        work.job = job
        job.start()
    }

    /** Reads live and die with this screen, so they are always allowed to start. */
    private fun readControl() = object : ExecutionControl {
        override fun requestConfirmation(effect: ADARBuiltInEffect.ConfirmationRequired) {
            effects.trySend(effect)
        }

        override fun tryStartExecuting(): Boolean = true
    }

    fun deliverOutcome(request: CommandRequest, result: CapabilityResult<Any?>) {
        inbox.trySend(LaneMessage.Outcome(request, result))
    }

    private fun streamed(
        catalog: StreamCatalog,
        streamId: String,
        correlationId: String,
        origin: CommandOrigin,
        update: StreamUpdate<Any?>,
    ) {
        recorder.record { stream(correlationId, streamId, catalog.stream(streamId)?.descriptor?.key?.output, update) }
        val mapper = definition.streamMappers[streamId]
        if (mapper == null) {
            if (update is StreamUpdate.Failed) effects.trySend(ADARBuiltInEffect.ErrorOccurred(update.error))
            return
        }
        val event = guarded(correlationId) { mapper(update) } ?: return
        apply(event, correlationId, UpdateSource.CAPABILITY_RESULT, origin, "$correlationId~${deliveries++}")
    }

    private fun cancelWork(correlationId: String) {
        streams.cancel(correlationId)
        operations.cancel(correlationId)
        if (interaction?.trigger?.correlationId == correlationId) abandonInteraction(LoopEndReason.CANCELLED)
        val matching = pending.filterValues { it.correlationId == correlationId }.keys.toList()
        if (matching.isEmpty()) return
        environment.record { TelemetryEvent.Cancelled(it, correlationId, CancellationScope.UI) }
        matching.forEach { token ->
            val work = pending.remove(token) ?: return@forEach
            work.job?.cancel()
            deliver(
                work.capabilityId, work.correlationId, work.interaction, work.origin, work.keyScope,
                CapabilityResult.Failure(ADARError.OperationCancelled(correlationId, CancellationScope.UI)),
            )
        }
    }

    private fun deliver(
        capabilityId: String,
        correlationId: String,
        interactionId: Long?,
        origin: CommandOrigin,
        keyScope: String,
        result: CapabilityResult<Any?>,
    ) {
        recorder.record { result(correlationId, capabilityId, result) }
        // A refused or failed model command must not be retried with more authority than it had.
        // Successful results are handled with the application's own (ADR-0021).
        val authority = if (result is CapabilityResult.Failure) origin else CommandOrigin.REDUCER
        mapResult(capabilityId, correlationId, result, authority, keyScope)
        if (interactionId != null) continueAfter(interactionId, capabilityId, result)
    }

    private fun mapResult(
        capabilityId: String,
        correlationId: String,
        result: CapabilityResult<Any?>,
        origin: CommandOrigin,
        keyScope: String,
    ) {
        val mapper = definition.resultMappers[capabilityId]
        if (mapper == null) {
            if (result is CapabilityResult.Failure) effects.trySend(ADARBuiltInEffect.ErrorOccurred(result.error))
            return
        }
        val event = guarded(correlationId) { mapper(result) } ?: return
        apply(event, correlationId, UpdateSource.CAPABILITY_RESULT, origin, keyScope)
    }

    // ---- telemetry ----

    private fun envelope(
        correlationId: String,
        source: EventSource,
        type: String,
        payload: kotlinx.serialization.json.JsonElement,
        version: Int,
    ) = ADAREventEnvelope(
        environment.ids.next(), correlationId, environment.clock.nowMillis(), source, instanceId, type, payload, version,
    )

    private fun accepted(envelope: ADAREventEnvelope) {
        recorder.record {
            // A lifecycle payload is just the phase, not one of the screen's events.
            val payload = if (envelope.eventType == ADAREventTypes.SCREEN_LIFECYCLE) {
                envelope.payload
            } else {
                clean(envelope.payload, definition.eventSerializer.descriptor)
            }
            RecordedEntry.Input(envelope.copy(payload = payload))
        }
        environment.record {
            TelemetryEvent.EventAccepted(
                it, envelope.correlationId, envelope.eventId, envelope.eventType, envelope.source, envelope.route,
            )
        }
    }

    private fun reject(envelope: ADAREventEnvelope, error: ADARError) {
        environment.record {
            TelemetryEvent.EventRejected(it, envelope.correlationId, envelope.eventId, envelope.eventType, error)
        }
    }
}

private val USER_REFUSED = setOf(StepStatus.DECLINED, StepStatus.CANCELLED)

/** Whether a value described by this could hold text from outside, as opposed to a number, flag or enum. */
private fun SerialDescriptor.hasFreeText(seen: MutableSet<String> = HashSet()): Boolean {
    if (kind == PrimitiveKind.STRING || kind == PrimitiveKind.CHAR) return true
    if (kind is PolymorphicKind || kind == SerialKind.CONTEXTUAL) return true
    if (!seen.add(serialName)) return false
    return elementDescriptors.any { it.hasFreeText(seen) }
}
