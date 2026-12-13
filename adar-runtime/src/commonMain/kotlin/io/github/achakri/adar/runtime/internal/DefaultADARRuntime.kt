@file:OptIn(InternalADARApi::class, ADARExtensionApi::class)

package io.github.achakri.adar.runtime.internal

import io.github.achakri.adar.observability.RecordedEntry
import io.github.achakri.adar.contracts.ADARExtensionApi
import io.github.achakri.adar.contracts.ApplicationContext
import io.github.achakri.adar.contracts.ExecutionStrategy
import io.github.achakri.adar.contracts.NavigationContext
import io.github.achakri.adar.contracts.SchemaRef
import io.github.achakri.adar.contracts.StrategyKind
import io.github.achakri.adar.runtime.DeterministicStrategy
import io.github.achakri.adar.runtime.StrategyEnvironment
import io.github.achakri.adar.capabilities.CapabilityRegistry
import io.github.achakri.adar.contracts.ADARApplicationState
import io.github.achakri.adar.contracts.ADARBuiltInEffect
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.Serializable
import io.github.achakri.adar.security.PolicyEngine
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARAppEffect
import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADAREventTypes
import io.github.achakri.adar.contracts.ADARException
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.ADARScreenSnapshot
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.AppLifecycle
import io.github.achakri.adar.contracts.BackStackEntry
import io.github.achakri.adar.contracts.Connectivity
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.Destination
import io.github.achakri.adar.contracts.EventSource
import io.github.achakri.adar.contracts.InternalADARApi
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.NavigationState
import io.github.achakri.adar.navigation.DestinationSpec
import io.github.achakri.adar.navigation.NavigationCoordinator
import io.github.achakri.adar.navigation.NavigationOrigin
import io.github.achakri.adar.navigation.NavigationOutcome
import io.github.achakri.adar.observability.TelemetryEvent
import io.github.achakri.adar.observability.filtered
import io.github.achakri.adar.runtime.ADARApplicationRuntime
import io.github.achakri.adar.runtime.ADARConfigBuilder
import io.github.achakri.adar.runtime.ADARScreen
import io.github.achakri.adar.runtime.AppScreenRegistration
import io.github.achakri.adar.runtime.OnSubjectChange
import io.github.achakri.adar.runtime.ScreenDefinition
import kotlinx.coroutines.CancellationException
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
    class Session(val session: ADARSession) : AppMessage
    class DeepLink(val uri: String) : AppMessage
}

@Serializable
private data class SavedScreen(val screenId: String, val schemaVersion: Int, val state: JsonElement)

@Serializable
private data class SavedState(
    /** Whose session this was; state is never restored for anyone else. */
    val subject: String?,
    val backStack: List<BackStackEntry>,
    val screens: Map<String, SavedScreen>,
    /** App-scoped screens by screen id. Absent in states saved before they existed. */
    val appScreens: Map<String, SavedScreen> = emptyMap(),
)

private const val MAX_SAVED_STATE_CHARS = 256 * 1024

private fun ADARSession.subject(): String? = (this as? ADARSession.Authenticated)?.subjectRef

internal class DefaultADARRuntime(private val config: ADARConfigBuilder) : ADARApplicationRuntime {
    private val definitions: Map<String, ScreenDefinition<*, *, *>> = config.screens.associateBy { it.screenId }
    private val appScreens = config.appScreens.associateBy { it.definition.screenId }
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

    private val policy = PolicyEngine(config.authorizers, config.clock)

    private val registry = CapabilityRegistry(
        config.capabilityOverride?.let { config.capabilities.map(it) } ?: config.capabilities,
    )

    private val strategies: Map<StrategyKind, ExecutionStrategy> = run {
        val environment = StrategyEnvironment(registry, config.clock)
        val built = config.strategyOverride ?: config.strategyFactories.flatMap { it(environment) }
        // The deterministic strategy is trusted, so nothing else may claim to be it.
        check(built.none { it.kind == StrategyKind.DETERMINISTIC }) { "Strategies cannot replace the deterministic one" }
        check(built.map { it.kind }.toSet().size == built.size) { "Only one strategy per kind" }
        built.associateBy { it.kind }
    }

    private val executor = ExecutionManager(
        registry,
        policy,
        environment,
        config.limits.maxConcurrentOperations,
        config.limits.confirmationTimeout,
        config.limits.idempotencyCacheTtl,
    )

    private val streams = StreamCatalog(
        config.streamOverride?.let { config.streams.map(it) } ?: config.streams,
        config.limits.maxActiveStreams,
    )

    private val coordinator = NavigationCoordinator(
        destinations = definitions.values.map { DestinationSpec(it.destination, it.access, it.agentExposed) },
        guards = listOf(policy.asNavigationGuard()) + config.guards,
        ids = config.ids,
    )

    private val operations = OperationManager(
        scope = CoroutineScope(runtimeScope.coroutineContext + SupervisorJob(runtimeScope.coroutineContext.job)),
        executor = executor,
        environment = environment,
        origin = object : OperationOrigin {
            override fun isAlive(instanceId: String) = instanceId in instances.value

            override fun deliver(instanceId: String, request: CommandRequest, result: CapabilityResult<Any?>) {
                instances.value[instanceId]?.deliverOutcome(request, result)
            }

            override fun effect(instanceId: String, effect: ADARAppEffect) {
                instances.value[instanceId]?.postEffect(effect)
            }
        },
        retained = config.limits.retainedOperations,
        subject = { sessionFlow.value.subject() },
        publish = { statuses -> publish { it.copy(operations = statuses) } },
    )

    private val runner = InteractionRunner(
        strategies,
        DeterministicStrategy(config.intentRules),
        policy,
        config.routing,
        environment,
        connectivity = { state.value.connectivity },
    )

    private val intents = IntentServices(
        runner,
        config.limits.maxAgentSteps,
        surroundings = { surroundings() },
        checkDestination = { coordinator.validate(it, NavigationOrigin.AGENT, sessionFlow.value) },
    )

    private val recorder: Recorder = Recorder(
        config.eventRecorder,
        config.recordingClassification,
        executor = { executor },
        destinationSchema = { definitions[it]?.destination?.params?.descriptor },
    )

    /** Last session the app lane acted on. */
    private var session: ADARSession = sessionFlow.value

    /** Whose screens are on the stack; lags the session until a switch has been dealt with. */
    private val screensBelongTo = MutableStateFlow(sessionFlow.value.subject())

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
        recorder.record { RecordedEntry.Header(ADARProtocol.ENVELOPE_VERSION, config.applicationId) }
        if (!started.compareAndSet(expect = false, update = true)) return
        session = sessionFlow.value
        screensBelongTo.value = session.subject()
        publish { it.copy(session = session) }
        val saved = decodeSaved()
        // App-scoped screens come first, so replays can match instances by creation order.
        createAppScreens(saved)
        // Applied before the lane starts, so the first screen exists when start() returns.
        if (!restore(saved)) {
            val fallback = config.unauthenticatedDestination
            val start = if (
                fallback != null &&
                coordinator.validate(config.startDestination, NavigationOrigin.SYSTEM, session) != null
            ) {
                fallback
            } else {
                config.startDestination
            }
            navigateNow(NavigationRequest.Push(start), NavigationOrigin.SYSTEM, config.ids.next(), null)
        }
        runtimeScope.launch {
            launch { sessionFlow.collect { inbox.trySend(AppMessage.Session(it)) } }
            for (message in inbox) guardedProcess(message)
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

    override suspend fun resolveConfirmation(confirmationId: String, approved: Boolean) {
        recorder.record { RecordedEntry.Confirmation(approved) }
        executor.resolveConfirmation(confirmationId, approved)
    }

    override suspend fun shutdown() {
        inbox.close()
        // Give submitted operations a moment to finish; the backend's idempotency covers the rest.
        operations.drain(config.limits.shutdownGrace)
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

    fun postConfirmation(confirmationId: String, approved: Boolean) {
        recorder.record { RecordedEntry.Confirmation(approved) }
        executor.resolveConfirmation(confirmationId, approved)
    }

    fun postDeepLink(uri: String) {
        inbox.trySend(AppMessage.DeepLink(uri))
    }

    fun saveState(): String {
        // In the middle of a user switch the screens are still the previous user's: save nothing.
        val switching = screensBelongTo.value != null && screensBelongTo.value != sessionFlow.value.subject()
        val stack = if (switching) emptyList() else state.value.navigation.backStack
        val screens = stack.mapNotNull { entry -> instances.value[entry.instanceId]?.let { persisted(it) } }.toMap()
        // A user switch not yet dealt with: only screens that survive it are saved.
        val appStates = appScreens.values
            .filter { !switching || it.onSubjectChange == OnSubjectChange.KEEP }
            .mapNotNull { instances.value[it.definition.screenId]?.let { instance -> persisted(instance) } }
            .associate { (_, screen) -> screen.screenId to screen }
        val saved = SavedState(sessionFlow.value.subject(), stack, screens, appStates)
        val encoded = ADARProtocol.json.encodeToString(SavedState.serializer(), saved)
        return if (encoded.length <= MAX_SAVED_STATE_CHARS) {
            encoded
        } else {
            ADARProtocol.json.encodeToString(SavedState.serializer(), saved.copy(screens = emptyMap(), appScreens = emptyMap()))
        }
    }

    private fun <S : ADARScreenState> persisted(instance: ScreenInstance<*, S, *>): Pair<String, SavedScreen>? {
        val definition = instance.definition
        if (!definition.persistState) return null
        val encoded = ADARProtocol.json.encodeToJsonElement(definition.stateSerializer, instance.state.value)
        return instance.instanceId to SavedScreen(definition.screenId, definition.stateSchemaVersion, encoded)
    }

    private fun decodeSaved(): SavedState? {
        val encoded = config.restoredState ?: return null
        return try {
            ADARProtocol.json.decodeFromString(SavedState.serializer(), encoded)
        } catch (e: IllegalArgumentException) { // includes SerializationException
            null
        }
    }

    /** Never restored for another user than the one who saved them. */
    private fun createAppScreens(saved: SavedState?) {
        val restorable = saved?.takeIf { it.subject == session.subject() }?.appScreens.orEmpty()
        val created = appScreens.values.mapNotNull { createApp(it, restorable[it.definition.screenId]) }
        instances.update { map -> map + created.associateBy { it.instanceId } }
    }

    private fun createApp(registration: io.github.achakri.adar.runtime.AppScreenRegistration, saved: SavedScreen?) = try {
        buildApp(registration, registration.definition, saved)
    } catch (e: Exception) {
        val id = registration.definition.screenId
        environment.record {
            TelemetryEvent.ExecutionFailed(it, null, ADARError.SchemaValidationFailed(id, "initialState threw"))
        }
        environment.programmingError("initialState of '$id' threw", e)
        null
    }

    /** All or nothing: any entry the current session may not see means a normal start. */
    private fun restore(saved: SavedState?): Boolean {
        if (saved == null) return false
        val allowed = saved.subject == session.subject() && saved.backStack.isNotEmpty() &&
            saved.backStack.all { coordinator.validate(it.destination, NavigationOrigin.SYSTEM, session) == null }
        if (!allowed) return false
        val created = saved.backStack.mapNotNull { create(it, saved.screens[it.instanceId]) }
        if (created.size != saved.backStack.size) {
            created.forEach { it.dispose() }
            return false
        }
        instances.update { it + created.associateBy { instance -> instance.instanceId } }
        publish { it.copy(navigation = NavigationState(saved.backStack)) }
        return true
    }

    /**
     * Signing out or switching user discards every screen. A refresh of the same user keeps them
     * unless the new session may no longer see one.
     */
    private suspend fun changeSession(next: ADARSession) {
        applySession(next)
        screensBelongTo.value = next.subject()
    }

    private suspend fun applySession(next: ADARSession) {
        val previous = session
        if (next == previous) return
        session = next
        publish { it.copy(session = next) }
        operations.onSessionChanged(next.epoch)
        operations.refresh()
        val switched = previous.subject() != null && previous.subject() != next.subject()
        val forbidden = state.value.navigation.backStack.any {
            coordinator.validate(it.destination, NavigationOrigin.SYSTEM, next) != null
        }
        if (switched) {
            operations.clearFinished()
            executor.clearCompleted()
            runner.resetBudget()
            resetAppScreens()
        }
        if (!switched && !forbidden) {
            instances.value.values.forEach { it.sessionChanged() }
            return
        }
        val signedOut = next !is ADARSession.Authenticated
        val target = config.unauthenticatedDestination?.takeIf { signedOut } ?: config.startDestination
        val correlationId = config.ids.next()
        navigateNow(NavigationRequest.ResetTo(target), NavigationOrigin.SYSTEM, correlationId, null)
        // The target itself was refused: never leave the old screens up.
        if (state.value.navigation.backStack.any {
                coordinator.validate(it.destination, NavigationOrigin.SYSTEM, next) != null
            }
        ) {
            config.unauthenticatedDestination?.let {
                navigateNow(NavigationRequest.ResetTo(it), NavigationOrigin.SYSTEM, correlationId, null)
            } ?: clearStack()
        }
    }

    /** RESET screens start over for the new user; KEEP screens only re-check what their streams may read. */
    private fun resetAppScreens() {
        appScreens.values.forEach { registration ->
            val id = registration.definition.screenId
            if (registration.onSubjectChange == OnSubjectChange.KEEP) {
                instances.value[id]?.sessionChanged()
            } else {
                dispose(id)
                createApp(registration, null)?.let { fresh -> instances.update { it + (id to fresh) } }
            }
        }
    }

    private fun clearStack() {
        val removed = state.value.navigation.backStack
        publish { it.copy(navigation = NavigationState(emptyList())) }
        removed.forEach { dispose(it.instanceId) }
    }

    private fun dispose(instanceId: String) {
        val removed = instances.value[instanceId] ?: return
        instances.update { it - instanceId }
        removed.dispose()
        operations.onScreenDisposed(instanceId)
    }

    private fun openDeepLink(uri: String) {
        val correlationId = config.ids.next()
        // The link is untrusted and the resolver is application code.
        val destination = try {
            config.deepLinkResolver?.resolve(uri)
        } catch (e: Exception) {
            null
        }
        if (destination == null) {
            environment.record { TelemetryEvent.NavigationDecided(it, correlationId, "DeepLink", null, false, null) }
            return
        }
        // Checked first, so a refused link does not wipe the current stack.
        val refusal = coordinator.validate(destination, NavigationOrigin.DEEP_LINK, session)
        if (refusal != null) {
            reject("DeepLink", refusal, correlationId, null)
            return
        }
        if (destination == config.startDestination) {
            navigateNow(NavigationRequest.ResetTo(destination), NavigationOrigin.DEEP_LINK, correlationId, null)
        } else {
            navigateNow(NavigationRequest.ResetTo(config.startDestination), NavigationOrigin.DEEP_LINK, correlationId, null)
            navigateNow(NavigationRequest.Push(destination), NavigationOrigin.DEEP_LINK, correlationId, null)
        }
    }

    private fun reject(name: String, error: ADARError, correlationId: String, originInstanceId: String?) {
        val reason: DenialReason? = (error as? ADARError.UnauthorizedOperation)?.reason
        environment.record { TelemetryEvent.NavigationDecided(it, correlationId, name, null, false, reason) }
        originInstanceId?.let { instances.value[it]?.postEffect(ADARBuiltInEffect.ErrorOccurred(error)) }
        val needsSignIn = reason == DenialReason.NOT_AUTHENTICATED || reason == DenialReason.SESSION_INVALID
        val signIn = config.unauthenticatedDestination
        // Never redirect a refusal of the sign-in screen itself: that would loop.
        val refused = (error as? ADARError.UnauthorizedOperation)?.subject
        if (needsSignIn && signIn != null && refused != signIn.id && state.value.navigation.top?.destination != signIn) {
            navigateNow(NavigationRequest.ResetTo(signIn), NavigationOrigin.SYSTEM, correlationId, null)
        }
    }

    private fun surroundings(): Pair<ApplicationContext, NavigationContext> {
        val current = state.value
        val session = sessionFlow.value as? ADARSession.Authenticated
        return ApplicationContext(
            config.applicationId, current.lifecycle, current.connectivity,
            authenticated = session != null, session?.permissions.orEmpty(), config.localeTag,
        ) to NavigationContext(
            current.navigation.top?.destination,
            current.navigation.backStack.map { it.destination.id },
            definitions.values.filter { it.agentExposed }
                .map { SchemaRef(it.screenId, it.destination.params.descriptor, it.agentDescription) },
        )
    }

    private fun changeLifecycle(lifecycle: AppLifecycle) {
        publish { it.copy(lifecycle = lifecycle) }
        instances.value.values.forEach { it.appMoved() }
        // Models are not worth running for a screen nobody is looking at.
        if (lifecycle == AppLifecycle.BACKGROUND) instances.value.values.forEach { it.stopInteractions() }
    }

    // ---- app lane ----

    /** Application code runs on this lane; if it throws, later sign-outs must still be handled. */
    private suspend fun guardedProcess(message: AppMessage) {
        try {
            process(message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            environment.record {
                TelemetryEvent.ExecutionFailed(it, null, ADARError.SchemaValidationFailed("runtime", "app lane"))
            }
            environment.programmingError("The application lane failed", e)
        }
    }

    private suspend fun process(message: AppMessage) {
        if (message is AppMessage.Navigate && message.origin == NavigationOrigin.USER && message.originInstanceId == null) {
            recorder.record { RecordedEntry.Navigation(navigation(message.request)) }
        }
        when (message) {
            is AppMessage.Envelope -> handle(message.envelope)
            is AppMessage.Navigate ->
                navigateNow(message.request, message.origin, message.correlationId, message.originInstanceId)
            is AppMessage.Lifecycle -> changeLifecycle(message.state)
            is AppMessage.Network -> publish { it.copy(connectivity = message.state) }
            is AppMessage.Cancel -> {
                // Detached operations have no screen to cancel them.
                operations.cancel(message.correlationId)
                instances.value.values.forEach { it.cancel(message.correlationId) }
            }
            is AppMessage.Session -> changeSession(message.session)
            is AppMessage.DeepLink -> openDeepLink(message.uri)
        }
    }

    private fun handle(envelope: ADAREventEnvelope) {
        if (!seen.add(envelope.eventId)) return
        val json = ADARProtocol.json
        try {
            when (envelope.eventType) {
                ADAREventTypes.APP_LIFECYCLE -> {
                    val lifecycle = json.decodeFromJsonElement(AppLifecycle.serializer(), envelope.payload)
                    changeLifecycle(lifecycle)
                }
                ADAREventTypes.CONNECTIVITY -> {
                    val connectivity = json.decodeFromJsonElement(Connectivity.serializer(), envelope.payload)
                    publish { it.copy(connectivity = connectivity) }
                }
                ADAREventTypes.NAVIGATION_REQUEST -> {
                    val request = json.decodeFromJsonElement(NavigationRequest.serializer(), envelope.payload)
                    // Never SYSTEM: the source is only what the envelope says about itself.
                    navigateNow(request, NavigationOrigin.USER, envelope.correlationId, null)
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
        val name = request::class.simpleName.orEmpty()
        val current = sessionFlow.value
        when (val outcome = coordinator.reduce(state.value.navigation, request, origin, current)) {
            is NavigationOutcome.Rejected -> reject(name, outcome.error, correlationId, originInstanceId)
            is NavigationOutcome.Accepted -> {
                // Instances exist before the new back stack is visible, so the UI can never race attach().
                val created = outcome.added.mapNotNull { create(it) }
                if (created.size != outcome.added.size) return
                instances.update { map -> map + created.associateBy { it.instanceId } }
                publish { it.copy(navigation = outcome.state) }
                outcome.removed.forEach { dispose(it.instanceId) }
                environment.record {
                    TelemetryEvent.NavigationDecided(
                        it, correlationId, name, outcome.state.top?.destination?.id, true, null,
                    )
                }
            }
        }
    }

    private fun create(entry: BackStackEntry, saved: SavedScreen? = null): ScreenInstance<*, *, *>? = try {
        build(entry, definitions.getValue(entry.destination.id), saved)
    } catch (e: Exception) {
        environment.record {
            TelemetryEvent.ExecutionFailed(
                it, null, ADARError.SchemaValidationFailed(entry.destination.id, "initialState threw"),
            )
        }
        environment.programmingError("initialState of '${entry.destination.id}' threw", e)
        null
    }

    private fun <P, S : ADARScreenState, E : ADARScreenEvent> build(
        entry: BackStackEntry,
        definition: ScreenDefinition<P, S, E>,
        saved: SavedScreen?,
    ): ScreenInstance<P, S, E> {
        val params = ADARProtocol.json.decodeFromJsonElement(definition.destination.params, entry.destination.params)
        return buildInstance(entry.instanceId, definition, params, saved, appScoped = false, owner = sessionFlow.value.subject())
    }

    private fun <S : ADARScreenState, E : ADARScreenEvent> buildApp(
        registration: io.github.achakri.adar.runtime.AppScreenRegistration,
        definition: ScreenDefinition<Unit, S, E>,
        saved: SavedScreen?,
    ): ScreenInstance<Unit, S, E> = buildInstance(
        definition.screenId, definition, Unit, saved, appScoped = true,
        // A kept screen outlives the user it was created for, so it must not refuse the next one.
        owner = sessionFlow.value.subject().takeIf { registration.onSubjectChange == OnSubjectChange.RESET },
    )

    private fun <P, S : ADARScreenState, E : ADARScreenEvent> buildInstance(
        instanceId: String,
        definition: ScreenDefinition<P, S, E>,
        params: P,
        saved: SavedScreen?,
        appScoped: Boolean,
        owner: String?,
    ): ScreenInstance<P, S, E> {
        val initial = restoredState(definition, saved) ?: definition.initialState(params)
        val parent = runtimeScope.coroutineContext.job
        return ScreenInstance(
            instanceId = instanceId,
            definition = definition,
            initial = initial,
            scope = CoroutineScope(runtimeScope.coroutineContext + SupervisorJob(parent)),
            mainScope = mainScope(),
            environment = environment,
            executor = executor,
            operations = operations,
            owner = owner,
            intents = intents,
            recorder = recorder,
            navigate = { command: ADARCommand.Navigate, correlationId, from, origin ->
                inbox.trySend(AppMessage.Navigate(command.request, origin, correlationId, from))
            },
            streamCatalog = streams,
            policy = policy,
            background = { state.value.lifecycle == AppLifecycle.BACKGROUND },
            dedupWindow = config.limits.dedupWindow,
            appScoped = appScoped,
        )
    }

    private fun <S : ADARScreenState> restoredState(definition: ScreenDefinition<*, S, *>, saved: SavedScreen?): S? {
        if (saved == null || !definition.persistState || saved.screenId != definition.screenId) return null
        val payload = if (saved.schemaVersion == definition.stateSchemaVersion) {
            saved.state
        } else {
            definition.stateMigration
                ?.upgraded(saved.schemaVersion, definition.stateSchemaVersion, saved.state)
                ?: return null
        }
        return try {
            ADARProtocol.json.decodeFromJsonElement(definition.stateSerializer, payload)
                .takeIf { definition.validator?.validate(it).isNullOrEmpty() }
        } catch (e: Exception) { // undecodable, or the validator threw
            null
        }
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
