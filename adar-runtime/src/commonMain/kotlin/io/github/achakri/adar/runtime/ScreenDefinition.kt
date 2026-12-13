package io.github.achakri.adar.runtime

import io.github.achakri.adar.contracts.ExperimentalADARLoop
import io.github.achakri.adar.contracts.SchemaMigration
import kotlinx.serialization.json.JsonElement
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.EventClass
import kotlinx.serialization.descriptors.SerialDescriptor
import io.github.achakri.adar.contracts.ADARException
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.contracts.StreamUpdate
import io.github.achakri.adar.state.StateProjector
import io.github.achakri.adar.state.StateValidator
import kotlinx.serialization.KSerializer

/** The registration of one screen: its destination, types and deterministic behaviour. */
public class ScreenDefinition<P, S : ADARScreenState, E : ADARScreenEvent> internal constructor(
    public val destination: DestinationKey<P>,
    public val stateSerializer: KSerializer<S>,
    public val eventSerializer: KSerializer<E>,
    public val stateSchemaVersion: Int,
    public val eventSchemaVersion: Int,
    internal val eventMigration: SchemaMigration?,
    internal val stateMigration: SchemaMigration?,
    internal val access: AccessRequirement,
    internal val initialState: (P) -> S,
    internal val reducer: StateProjector<S, E>,
    internal val resultMappers: Map<String, (CapabilityResult<Any?>) -> E?>,
    internal val lifecycleMapper: ((ScreenLifecycle) -> E?)?,
    internal val validator: StateValidator<S>?,
    internal val persistState: Boolean,
    internal val agentExposed: Boolean,
    internal val agentDescription: String?,
    internal val classifier: ((E) -> EventClass)?,
    internal val agentEvents: Map<String, SerialDescriptor>,
    internal val intentFallback: ((E, ADARError) -> E?)?,
    internal val intentCompleted: ((E) -> E?)?,
    internal val agentLoopEnded: ((E, AgentLoopOutcome) -> E?)?,
    internal val streamMappers: Map<String, (StreamUpdate<Any?>) -> E?>,
) {
    init {
        require(eventMigration == null || eventMigration.oldestSupported < eventSchemaVersion) {
            "No event version older than $eventSchemaVersion to migrate from"
        }
        require(stateMigration == null || stateMigration.oldestSupported < stateSchemaVersion) {
            "No state version older than $stateSchemaVersion to migrate from"
        }
    }

    public val screenId: String get() = destination.id

    /** Typed handle for a live instance of this screen. */
    public fun attach(runtime: ADARApplicationRuntime, instanceId: String): ADARScreen<S, E> {
        val handle = runtime.attach(instanceId)
        require(handle.definition === this) { "Instance $instanceId is not a '$screenId' screen" }
        @Suppress("UNCHECKED_CAST")
        return handle as ADARScreen<S, E>
    }

    /**
     * Like [attach], but null when the instance no longer exists. A UI can ask for a screen that was
     * popped before it first rendered; Swift cannot catch the exception [attach] would throw.
     */
    public fun attachOrNull(runtime: ADARApplicationRuntime, instanceId: String): ADARScreen<S, E>? = try {
        attach(runtime, instanceId)
    } catch (e: ADARException) {
        null
    }
}

/** Declares one screen: its state, reducer, results and, optionally, intents. */
public class ScreenBuilder<P, S : ADARScreenState, E : ADARScreenEvent> internal constructor() {
    public var stateSchemaVersion: Int = 1
    public var eventSchemaVersion: Int = 1
    private var eventMigration: SchemaMigration? = null
    private var stateMigration: SchemaMigration? = null

    /** Accepts events of older versions. The payload includes its "type", which may be renamed. */
    public fun migrateEvents(oldestSupported: Int, upgrade: (fromVersion: Int, payload: JsonElement) -> JsonElement) {
        eventMigration = SchemaMigration(oldestSupported, upgrade)
    }

    /** Restores state saved by older versions. */
    public fun migrateState(oldestSupported: Int, upgrade: (fromVersion: Int, payload: JsonElement) -> JsonElement) {
        stateMigration = SchemaMigration(oldestSupported, upgrade)
    }
    public var access: AccessRequirement = AccessRequirement.None

    /**
     * Include this screen's state in `saveState()`. Mark in-flight flags `@Transient` so a restored
     * screen does not claim to be busy with work that died with the process.
     */
    public var persistState: Boolean = false

    private var initialState: ((P) -> S)? = null
    private var reducer: StateProjector<S, E>? = null
    private val resultMappers = mutableMapOf<String, (CapabilityResult<Any?>) -> E?>()
    private var lifecycleMapper: ((ScreenLifecycle) -> E?)? = null
    private val streamMappers = mutableMapOf<String, (StreamUpdate<Any?>) -> E?>()
    private var validator: StateValidator<S>? = null
    private var classifier: ((E) -> EventClass)? = null
    private val agentEvents = mutableMapOf<String, SerialDescriptor>()
    private var intentFallback: ((E, ADARError) -> E?)? = null
    private var intentCompleted: ((E) -> E?)? = null
    private var agentLoopEnded: ((E, AgentLoopOutcome) -> E?)? = null

    /** Whether a proposal may navigate here. */
    public var agentExposed: Boolean = false

    /** Tells a model what opening this screen is for. Trusted text written by the application. */
    public var agentDescription: String? = null

    /** Marks which events are intents. Everything is deterministic unless this says otherwise. */
    public fun classify(classifier: (E) -> EventClass) {
        this.classifier = classifier
    }

    /** The events a proposal may send to this screen. */
    public fun agentEvents(vararg events: KSerializer<out E>) {
        events.forEach { agentEvents[it.descriptor.serialName] = it.descriptor }
    }

    /** The screen's answer when an intent could not be handled. */
    public fun intentFallback(map: (event: E, error: ADARError) -> E?) {
        intentFallback = map
    }

    /** Called once an intent's work has finished, for example to stop a progress indicator. */
    public fun intentCompleted(map: (event: E) -> E?) {
        intentCompleted = map
    }

    /**
     * Called when a model-driven interaction ends, with how it ended. When set, it replaces [intentCompleted]
     * and [intentFallback] for those interactions, so the screen writes what the user reads, not the model.
     */
    @ExperimentalADARLoop
    public fun onAgentLoopEnded(map: (event: E, outcome: AgentLoopOutcome) -> E?) {
        agentLoopEnded = map
    }

    public fun initialState(factory: (params: P) -> S) {
        initialState = factory
    }

    public fun reducer(projector: StateProjector<S, E>) {
        reducer = projector
    }

    /** Turns a capability outcome into one of this screen's events. */
    public fun <O> onResult(capability: CapabilityKey<*, O>, map: (CapabilityResult<O>) -> E?) {
        @Suppress("UNCHECKED_CAST")
        resultMappers[capability.id] = map as (CapabilityResult<Any?>) -> E?
    }

    /**
     * Turns what a stream reports into one of this screen's events. Do not observe again on every
     * failure: a refusal would repeat forever.
     */
    public fun <O> onStream(stream: CapabilityKey<*, O>, map: (StreamUpdate<O>) -> E?) {
        @Suppress("UNCHECKED_CAST")
        streamMappers[stream.id] = map as (StreamUpdate<Any?>) -> E?
    }

    public fun onLifecycle(map: (ScreenLifecycle) -> E?) {
        lifecycleMapper = map
    }

    public fun validate(validator: StateValidator<S>) {
        this.validator = validator
    }

    internal fun build(
        destination: DestinationKey<P>,
        state: KSerializer<S>,
        events: KSerializer<E>,
    ) = ScreenDefinition(
        destination, state, events, stateSchemaVersion, eventSchemaVersion, eventMigration, stateMigration, access,
        checkNotNull(initialState) { "Screen '${destination.id}' needs initialState { }" },
        checkNotNull(reducer) { "Screen '${destination.id}' needs a reducer { }" },
        resultMappers.toMap(), lifecycleMapper, validator, persistState,
        agentExposed, agentDescription, classifier, agentEvents.toMap(), intentFallback, intentCompleted,
        agentLoopEnded, streamMappers.toMap(),
    )
}

public fun <P, S : ADARScreenState, E : ADARScreenEvent> screenDefinition(
    destination: DestinationKey<P>,
    state: KSerializer<S>,
    events: KSerializer<E>,
    build: ScreenBuilder<P, S, E>.() -> Unit,
): ScreenDefinition<P, S, E> = ScreenBuilder<P, S, E>().apply(build).build(destination, state, events)
