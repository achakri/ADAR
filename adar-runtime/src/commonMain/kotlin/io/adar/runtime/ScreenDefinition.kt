package io.adar.runtime

import io.adar.contracts.ADARException
import io.adar.contracts.ADARScreenEvent
import io.adar.contracts.ADARScreenState
import io.adar.contracts.AccessRequirement
import io.adar.contracts.CapabilityKey
import io.adar.contracts.CapabilityResult
import io.adar.contracts.DestinationKey
import io.adar.contracts.ScreenLifecycle
import io.adar.state.StateProjector
import io.adar.state.StateValidator
import kotlinx.serialization.KSerializer

/** The registration of one screen: its destination, types and deterministic behaviour. */
public class ScreenDefinition<P, S : ADARScreenState, E : ADARScreenEvent> internal constructor(
    public val destination: DestinationKey<P>,
    public val stateSerializer: KSerializer<S>,
    public val eventSerializer: KSerializer<E>,
    public val stateSchemaVersion: Int,
    public val eventSchemaVersion: Int,
    internal val access: AccessRequirement,
    internal val initialState: (P) -> S,
    internal val reducer: StateProjector<S, E>,
    internal val resultMappers: Map<String, (CapabilityResult<Any?>) -> E?>,
    internal val lifecycleMapper: ((ScreenLifecycle) -> E?)?,
    internal val validator: StateValidator<S>?,
    internal val persistState: Boolean,
) {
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

public class ScreenBuilder<P, S : ADARScreenState, E : ADARScreenEvent> internal constructor() {
    public var stateSchemaVersion: Int = 1
    public var eventSchemaVersion: Int = 1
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
    private var validator: StateValidator<S>? = null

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
        destination, state, events, stateSchemaVersion, eventSchemaVersion, access,
        checkNotNull(initialState) { "Screen '${destination.id}' needs initialState { }" },
        checkNotNull(reducer) { "Screen '${destination.id}' needs a reducer { }" },
        resultMappers.toMap(), lifecycleMapper, validator, persistState,
    )
}

public fun <P, S : ADARScreenState, E : ADARScreenEvent> screenDefinition(
    destination: DestinationKey<P>,
    state: KSerializer<S>,
    events: KSerializer<E>,
    build: ScreenBuilder<P, S, E>.() -> Unit,
): ScreenDefinition<P, S, E> = ScreenBuilder<P, S, E>().apply(build).build(destination, state, events)
