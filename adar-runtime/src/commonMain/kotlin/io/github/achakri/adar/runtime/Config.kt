@file:OptIn(ADARExtensionApi::class)

package io.github.achakri.adar.runtime

import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.observability.EventRecorder
import io.github.achakri.adar.contracts.ADARExtensionApi
import io.github.achakri.adar.contracts.ExecutionStrategy
import io.github.achakri.adar.capabilities.AgentExposure
import io.github.achakri.adar.capabilities.Capability
import io.github.achakri.adar.capabilities.ConfirmationRequirement
import io.github.achakri.adar.capabilities.StreamCapability
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.capabilities.CapabilityProvider
import io.github.achakri.adar.contracts.ADARClock
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.Destination
import io.github.achakri.adar.contracts.IdGenerator
import io.github.achakri.adar.contracts.SessionProvider
import io.github.achakri.adar.navigation.DeepLinkResolver
import io.github.achakri.adar.navigation.NavigationGuard
import io.github.achakri.adar.observability.ADARTelemetry
import io.github.achakri.adar.observability.DiagnosticLevel
import io.github.achakri.adar.security.CapabilityAuthorizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Where the runtime delivers callbacks and does its work. */
public data class ADARDispatchers(val main: CoroutineDispatcher, val default: CoroutineDispatcher) {
    public companion object {
        public val Default: ADARDispatchers get() = ADARDispatchers(Dispatchers.Main, Dispatchers.Default)
    }
}

/** Bounds on concurrency, waiting and remembered work. */
public data class RuntimeLimits(
    val maxConcurrentOperations: Int = 8,
    /** Number of recent event ids each lane remembers for duplicate detection. */
    val dedupWindow: Int = 512,
    val confirmationTimeout: Duration = 2.minutes,
    /** Side-effecting operations kept visible in the application state. */
    val retainedOperations: Int = 20,
    val idempotencyCacheTtl: Duration = 5.minutes,
    val shutdownGrace: Duration = 2.seconds,
    /** Proposals per intent: the first plus follow-ups after capability results. */
    val maxAgentSteps: Int = 4,
    /** Streams collected at once, across all screens. */
    val maxActiveStreams: Int = 16,
)

/** What happens to an app-scoped screen when the signed-in user changes (sign-out, or another user signs in). */
public enum class OnSubjectChange {
    /** The instance is disposed (state, timers and streams) and re-created from `initialState`. The default. */
    RESET,

    /** The instance continues untouched; its streams are re-authorized against the new session. */
    KEEP,
}

internal class AppScreenRegistration(val definition: ScreenDefinition<Unit, *, *>, val onSubjectChange: OnSubjectChange)

/** The configuration block of `ADAR.create { }`. */
public class ADARConfigBuilder internal constructor() {
    public lateinit var applicationId: String
    public lateinit var startDestination: Destination

    /** Shown when nobody is signed in and the current screens require it. */
    public var unauthenticatedDestination: Destination? = null

    /** A string previously returned by `ADARPlatformBridge.saveState()`. */
    public var restoredState: String? = null

    public var localeTag: String = "en"

    @ADARExtensionApi
    public var routing: RoutingConfig = RoutingConfig()
    public var sessionProvider: SessionProvider = SessionProvider.Anonymous
    public var dispatchers: ADARDispatchers = ADARDispatchers.Default
    public var clock: ADARClock = ADARClock.System
    public var ids: IdGenerator = IdGenerator.Random
    public var telemetry: ADARTelemetry = ADARTelemetry.None
    public var diagnosticLevel: DiagnosticLevel = DiagnosticLevel.ERRORS
    public var limits: RuntimeLimits = RuntimeLimits()

    /** Surface programming errors as uncaught exceptions. For tests and debug builds. */
    public var strictMode: Boolean = false

    internal val screens = mutableListOf<ScreenDefinition<*, *, *>>()
    internal val appScreens = mutableListOf<AppScreenRegistration>()
    internal val capabilities = mutableListOf<Capability<*, *>>()
    internal val streams = mutableListOf<StreamCapability<*, *>>()
    internal var streamOverride: ((StreamCapability<*, *>) -> StreamCapability<*, *>)? = null
    internal val authorizers = mutableListOf<CapabilityAuthorizer>()
    internal val guards = mutableListOf<NavigationGuard>()
    internal var deepLinkResolver: DeepLinkResolver? = null

    internal var eventRecorder: EventRecorder? = null
    internal var recordingClassification = DataClassification.INTERNAL
    internal var capabilityOverride: ((Capability<*, *>) -> Capability<*, *>)? = null
    internal var strategyOverride: List<ExecutionStrategy>? = null

    /**
     * Records the session for replay. Data above [maxClassification] is removed first, and secrets
     * always are; keeping less than a flow needs makes that recording impossible to replay.
     */
    public fun recorder(recorder: EventRecorder, maxClassification: DataClassification = DataClassification.INTERNAL) {
        eventRecorder = recorder
        recordingClassification = maxClassification
    }

    /** For replay tools: swaps every capability and strategy for recorded stand-ins. */
    @ADARExtensionApi
    public fun replaceForReplay(
        capability: (Capability<*, *>) -> Capability<*, *>,
        strategies: List<ExecutionStrategy>,
        stream: (StreamCapability<*, *>) -> StreamCapability<*, *> = { it },
    ) {
        capabilityOverride = capability
        strategyOverride = strategies
        streamOverride = stream
    }

    internal val intentRules = mutableListOf<IntentRule>()
    internal val strategyFactories = mutableListOf<(StrategyEnvironment) -> List<ExecutionStrategy>>()

    public fun intentRule(rule: IntentRule) {
        intentRules += rule
    }

    /** Extension point for intelligence add-ons such as adar-agent's `intelligence { }`. */
    @ADARExtensionApi
    public fun strategies(factory: (StrategyEnvironment) -> List<ExecutionStrategy>) {
        strategyFactories += factory
    }

    public fun authorizer(authorizer: CapabilityAuthorizer) {
        authorizers += authorizer
    }

    public fun navigationGuard(guard: NavigationGuard) {
        guards += guard
    }

    public fun deepLinks(resolver: DeepLinkResolver) {
        deepLinkResolver = resolver
    }

    public fun registerScreen(definition: ScreenDefinition<*, *, *>) {
        screens += definition
    }

    /**
     * Registers an app-scoped screen: exactly one instance per runtime, created by `start()`, never on the
     * back stack and never popped. Its instance id is its screen id (`definition.screenId`), so
     * `definition.attach(runtime, definition.screenId)` or [ScreenDefinition.attachAppScoped] gives the handle,
     * and `runtime.dispatch` routes to it by that id. Its `WHILE_VISIBLE` streams run while the app is in the
     * foreground. It cannot be navigated to, must be open to anyone (`access` stays `None`; its capabilities
     * are still authorized) and its id must differ from every other screen's.
     * [onSubjectChange] decides what a change of signed-in user does to it.
     */
    public fun registerAppScreen(
        definition: ScreenDefinition<Unit, *, *>,
        onSubjectChange: OnSubjectChange = OnSubjectChange.RESET,
    ) {
        appScreens += AppScreenRegistration(definition, onSubjectChange)
    }

    public fun registerCapability(capability: Capability<*, *>) {
        capabilities += capability
    }

    public fun registerCapability(provider: CapabilityProvider) {
        capabilities += provider.capabilities
    }

    /** A live, read-only source. Its id must not clash with any capability's. */
    public fun registerStream(stream: StreamCapability<*, *>) {
        streams += stream
    }

    internal fun validate() {
        check(::applicationId.isInitialized && applicationId.isNotBlank()) { "applicationId is required" }
        check(::startDestination.isInitialized) { "startDestination is required" }
        val duplicates = screens.groupBy { it.screenId }.filterValues { it.size > 1 }.keys
        check(duplicates.isEmpty()) { "Duplicate screen ids: $duplicates" }
        val appIds = appScreens.map { it.definition.screenId }
        check(appIds.distinct().size == appIds.size && appIds.none { id -> screens.any { it.screenId == id } }) {
            "App-scoped screen ids must be unique and differ from every other screen's: $appIds"
        }
        check(appScreens.all { it.definition.access == AccessRequirement.None }) {
            "App-scoped screens must be open to anyone (access = None)"
        }
        check(screens.any { it.screenId == startDestination.id }) {
            "startDestination '${startDestination.id}' has no registered screen"
        }
        unauthenticatedDestination?.let { destination ->
            val screen = screens.firstOrNull { it.screenId == destination.id }
            check(screen != null && screen.access == AccessRequirement.None) {
                "unauthenticatedDestination '${destination.id}' must be a registered screen open to anyone"
            }
        }
        check(limits.maxConcurrentOperations > 0 && limits.dedupWindow > 0 && limits.maxActiveStreams > 0) {
            "limits must be positive"
        }
        val ids = streams.map { it.descriptor.id } + capabilities.map { it.descriptor.id }
        streams.forEach {
            val descriptor = it.descriptor
            check(descriptor.sideEffect == SideEffect.READ_ONLY) { "Stream '${descriptor.id}' must be read-only" }
            check(descriptor.confirmation == ConfirmationRequirement.NEVER) {
                "Stream '${descriptor.id}' cannot ask for confirmation"
            }
            check(descriptor.agentExposure == AgentExposure.HIDDEN) { "Stream '${descriptor.id}' cannot be proposable" }
            check(ids.count { id -> id == descriptor.id } == 1) { "Duplicate id '${descriptor.id}'" }
        }
    }
}
