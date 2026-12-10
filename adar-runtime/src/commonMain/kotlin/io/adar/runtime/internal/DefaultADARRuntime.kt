@file:OptIn(InternalADARApi::class)

package io.adar.runtime.internal

import io.adar.capabilities.CapabilityRegistry
import io.adar.contracts.ADARApplicationState
import io.adar.contracts.ADARBuiltInEffect
import io.adar.contracts.ADARCommand
import io.adar.contracts.ADARError
import io.adar.contracts.ADAREventEnvelope
import io.adar.contracts.ADAREventTypes
import io.adar.contracts.ADARException
import io.adar.contracts.ADARProtocol
import io.adar.contracts.ADARScreenSnapshot
import io.adar.contracts.ADARSession
import io.adar.contracts.AppLifecycle
import io.adar.contracts.BackStackEntry
import io.adar.contracts.Connectivity
import io.adar.contracts.DenialReason
import io.adar.contracts.Destination
import io.adar.contracts.EventSource
import io.adar.contracts.InternalADARApi
import io.adar.contracts.NavigationRequest
import io.adar.contracts.NavigationState
import io.adar.navigation.DestinationSpec
import io.adar.navigation.NavigationCoordinator
import io.adar.navigation.NavigationGuard
import io.adar.navigation.NavigationOrigin
import io.adar.navigation.NavigationOutcome
import io.adar.observability.TelemetryEvent
import io.adar.observability.filtered
import io.adar.runtime.ADARApplicationRuntime
import io.adar.runtime.ADARConfigBuilder
import io.adar.runtime.ADARScreen
import io.adar.runtime.ScreenDefinition
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.coroutines.EmptyCoroutineContext

private sealed interface AppMessage {
    class Envelope(val envelope: ADAREventEnvelope) : AppMessage
    class Navigate(
        val request: NavigationRequest,
        val origin: NavigationOrigin,
        val correlationId: String,
        val originInstanceId: String?,
    ) : AppMessage
    class Lifecycle(val state: AppLifecycle) : AppMessage
    class Network(val state: Connectivity) : AppMessage
    class Cancel(val correlationId: String) : AppMessage
}

internal class DefaultADARRuntime(private val config: ADARConfigBuilder) : ADARApplicationRuntime {
    private val definitions: Map<String, ScreenDefinition<*, *, *>> = config.screens.associateBy { it.screenId }
    private val sessionFlow = config.sessionProvider.session()

    private val handler = CoroutineExceptionHandler { _, _ ->
        environment.record {
            TelemetryEvent.ExecutionFailed(it, null, ADARError.SchemaValidationFailed("runtime", "uncaught exception"))
        }
    }
    private val runtimeScope: CoroutineScope = CoroutineScope(
        SupervisorJob() + config.dispatchers.default + if (config.strictMode) EmptyCoroutineContext else handler,
    )

    private val environment: Environment = Environment(
        clock = config.clock,
        ids = config.ids,
        telemetry = config.telemetry.filtered(config.diagnosticLevel),
        session = { sessionFlow.value },
        strict = config.strictMode,
        scope = { runtimeScope },
    )

    private val executor = ExecutionManager(
        CapabilityRegistry(config.capabilities),
        environment,
        config.limits.maxConcurrentOperations,
    )

    private val coordinator = NavigationCoordinator(
        destinations = definitions.values.map { DestinationSpec(it.destination, it.access) },
        guards = listOf(
            NavigationGuard { spec, _, session -> accessDenial(spec.key.id, spec.access, session, config.clock.nowMillis()) },
        ),
        ids = config.ids,
    )

    private val state = MutableStateFlow(
        ADARApplicationState(
            revision = 0,
            lifecycle = AppLifecycle.STARTING,
            session = sessionFlow.value,
            connectivity = Connectivity.UNKNOWN,
            navigation = NavigationState(emptyList()),
            operations = emptyList(),
        ),
    )
    override val applicationState: StateFlow<ADARApplicationState> = state.asStateFlow()

    private val instances = MutableStateFlow<Map<String, ScreenInstance<*, *, *>>>(emptyMap())
    private val inbox = Channel<AppMessage>(Channel.UNLIMITED)
    private val seen = LruSet(config.limits.dedupWindow)
    private val started = MutableStateFlow(false)

    override fun start() {
        if (!started.compareAndSet(expect = false, update = true)) return
        // Applied before the lane starts, so the first screen exists when start() returns.
        navigateNow(NavigationRequest.Push(config.startDestination), NavigationOrigin.SYSTEM, config.ids.next(), null)
        runtimeScope.launch {
            launch { sessionFlow.collect { session -> publish { it.copy(session = session) } } }
            for (message in inbox) process(message)
        }
    }

    override fun observeScreen(screenId: String): StateFlow<ADARScreenSnapshot<*>> = instance(screenId).store.snapshot

    override fun attach(instanceId: String): ADARScreen<*, *> = instance(instanceId).handle

    override suspend fun dispatch(event: ADAREventEnvelope) {
        val route = event.route
        val forApplication = route == null ||
            event.source == EventSource.NAVIGATION ||
            event.eventType == ADAREventTypes.APP_LIFECYCLE ||
            event.eventType == ADAREventTypes.CONNECTIVITY
        if (forApplication) {
            inbox.trySend(AppMessage.Envelope(event))
            return
        }
        val target = instances.value[route]
        if (target == null) rejectUnsupported(event) else target.post(event, null)
    }

    override suspend fun navigate(destination: Destination) {
        navigate(NavigationRequest.Push(destination))
    }

    override suspend fun navigate(request: NavigationRequest) {
        postNavigation(request)
    }

    override suspend fun cancel(correlationId: String) {
        inbox.trySend(AppMessage.Cancel(correlationId))
    }

    override suspend fun shutdown() {
        inbox.close()
        instances.value.values.forEach { it.dispose() }
        instances.value = emptyMap()
        publish { it.copy(lifecycle = AppLifecycle.SHUTDOWN) }
        runtimeScope.cancel()
    }

    // ---- non-suspending entry points for the platform bridge ----

    fun mainScope(): CoroutineScope =
        CoroutineScope(runtimeScope.coroutineContext + SupervisorJob(runtimeScope.coroutineContext.job) + config.dispatchers.main)

    fun postNavigation(request: NavigationRequest) {
        inbox.trySend(AppMessage.Navigate(request, NavigationOrigin.USER, config.ids.next(), null))
    }

    fun postLifecycle(lifecycle: AppLifecycle) {
        inbox.trySend(AppMessage.Lifecycle(lifecycle))
    }

    fun postConnectivity(connectivity: Connectivity) {
        inbox.trySend(AppMessage.Network(connectivity))
    }

    // ---- app lane ----

    private fun process(message: AppMessage) {
        when (message) {
            is AppMessage.Envelope -> handle(message.envelope)
            is AppMessage.Navigate ->
                navigateNow(message.request, message.origin, message.correlationId, message.originInstanceId)
            is AppMessage.Lifecycle -> publish { it.copy(lifecycle = message.state) }
            is AppMessage.Network -> publish { it.copy(connectivity = message.state) }
            is AppMessage.Cancel -> instances.value.values.forEach { it.cancel(message.correlationId) }
        }
    }

    private fun handle(envelope: ADAREventEnvelope) {
        if (!seen.add(envelope.eventId)) return
        val json = ADARProtocol.json
        try {
            when (envelope.eventType) {
                ADAREventTypes.APP_LIFECYCLE -> {
                    val lifecycle = json.decodeFromJsonElement(AppLifecycle.serializer(), envelope.payload)
                    publish { it.copy(lifecycle = lifecycle) }
                }
                ADAREventTypes.CONNECTIVITY -> {
                    val connectivity = json.decodeFromJsonElement(Connectivity.serializer(), envelope.payload)
                    publish { it.copy(connectivity = connectivity) }
                }
                ADAREventTypes.NAVIGATION_REQUEST -> {
                    val request = json.decodeFromJsonElement(NavigationRequest.serializer(), envelope.payload)
                    val origin =
                        if (envelope.source == EventSource.SYSTEM) NavigationOrigin.SYSTEM else NavigationOrigin.USER
                    navigateNow(request, origin, envelope.correlationId, null)
                }
                else -> rejectUnsupported(envelope)
            }
        } catch (e: IllegalArgumentException) { // includes SerializationException
            environment.record {
                TelemetryEvent.EventRejected(
                    it, envelope.correlationId, envelope.eventId, envelope.eventType,
                    ADARError.SchemaValidationFailed(envelope.eventType, "payload does not decode"),
                )
            }
        }
    }

    private fun navigateNow(
        request: NavigationRequest,
        origin: NavigationOrigin,
        correlationId: String,
        originInstanceId: String?,
    ) {
        val session: ADARSession = sessionFlow.value
        val name = request::class.simpleName.orEmpty()
        when (val outcome = coordinator.reduce(state.value.navigation, request, origin, session)) {
            is NavigationOutcome.Rejected -> {
                val error = outcome.error
                val reason: DenialReason? = (error as? ADARError.UnauthorizedOperation)?.reason
                environment.record { TelemetryEvent.NavigationDecided(it, correlationId, name, null, false, reason) }
                originInstanceId?.let { instances.value[it]?.postEffect(ADARBuiltInEffect.ErrorOccurred(error)) }
            }
            is NavigationOutcome.Accepted -> {
                // Instances exist before the new back stack is visible, so the UI can never race attach().
                val created = outcome.added.mapNotNull { create(it) }
                if (created.size != outcome.added.size) return
                instances.update { map -> map + created.associateBy { it.instanceId } }
                publish { it.copy(navigation = outcome.state) }
                outcome.removed.forEach { entry ->
                    val removed = instances.value[entry.instanceId]
                    instances.update { it - entry.instanceId }
                    removed?.dispose()
                }
                environment.record {
                    TelemetryEvent.NavigationDecided(
                        it, correlationId, name, outcome.state.top?.destination?.id, true, null,
                    )
                }
            }
        }
    }

    private fun create(entry: BackStackEntry): ScreenInstance<*, *, *>? = try {
        build(entry, definitions.getValue(entry.destination.id))
    } catch (e: Exception) {
        environment.record {
            TelemetryEvent.ExecutionFailed(
                it, null, ADARError.SchemaValidationFailed(entry.destination.id, "initialState threw"),
            )
        }
        environment.programmingError("initialState of '${entry.destination.id}' threw", e)
        null
    }

    private fun <P, S : io.adar.contracts.ADARScreenState, E : io.adar.contracts.ADARScreenEvent> build(
        entry: BackStackEntry,
        definition: ScreenDefinition<P, S, E>,
    ): ScreenInstance<P, S, E> {
        val params = ADARProtocol.json.decodeFromJsonElement(definition.destination.params, entry.destination.params)
        val initial = definition.initialState(params)
        val parent = runtimeScope.coroutineContext.job
        return ScreenInstance(
            instanceId = entry.instanceId,
            definition = definition,
            initial = initial,
            scope = CoroutineScope(runtimeScope.coroutineContext + SupervisorJob(parent)),
            mainScope = mainScope(),
            environment = environment,
            executor = executor,
            navigate = { command: ADARCommand.Navigate, correlationId, origin ->
                inbox.trySend(AppMessage.Navigate(command.request, NavigationOrigin.REDUCER, correlationId, origin))
            },
            dedupWindow = config.limits.dedupWindow,
        )
    }

    private inline fun publish(change: (ADARApplicationState) -> ADARApplicationState) {
        state.update { current ->
            val next = change(current)
            if (next == current) current else next.copy(revision = current.revision + 1)
        }
    }

    private fun instance(id: String): ScreenInstance<*, *, *> = instances.value[id]
        ?: throw ADARException(ADARError.UnsupportedEvent("adar.screen.attach", id))

    private fun rejectUnsupported(envelope: ADAREventEnvelope) {
        environment.record {
            TelemetryEvent.EventRejected(
                it, envelope.correlationId, envelope.eventId, envelope.eventType,
                ADARError.UnsupportedEvent(envelope.eventType, envelope.route),
            )
        }
    }
}
