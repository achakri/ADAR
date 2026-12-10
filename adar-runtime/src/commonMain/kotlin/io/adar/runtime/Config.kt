package io.adar.runtime

import io.adar.capabilities.Capability
import io.adar.capabilities.CapabilityProvider
import io.adar.contracts.ADARClock
import io.adar.contracts.Destination
import io.adar.contracts.IdGenerator
import io.adar.contracts.SessionProvider
import io.adar.observability.ADARTelemetry
import io.adar.observability.DiagnosticLevel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

public data class ADARDispatchers(val main: CoroutineDispatcher, val default: CoroutineDispatcher) {
    public companion object {
        public val Default: ADARDispatchers get() = ADARDispatchers(Dispatchers.Main, Dispatchers.Default)
    }
}

public data class RuntimeLimits(
    val maxConcurrentOperations: Int = 8,
    /** Number of recent event ids each lane remembers for duplicate detection. */
    val dedupWindow: Int = 512,
)

public class ADARConfigBuilder internal constructor() {
    public lateinit var applicationId: String
    public lateinit var startDestination: Destination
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
    internal val capabilities = mutableListOf<Capability<*, *>>()

    public fun registerScreen(definition: ScreenDefinition<*, *, *>) {
        screens += definition
    }

    public fun registerCapability(capability: Capability<*, *>) {
        capabilities += capability
    }

    public fun registerCapability(provider: CapabilityProvider) {
        capabilities += provider.capabilities
    }

    internal fun validate() {
        check(::applicationId.isInitialized && applicationId.isNotBlank()) { "applicationId is required" }
        check(::startDestination.isInitialized) { "startDestination is required" }
        val duplicates = screens.groupBy { it.screenId }.filterValues { it.size > 1 }.keys
        check(duplicates.isEmpty()) { "Duplicate screen ids: $duplicates" }
        check(screens.any { it.screenId == startDestination.id }) {
            "startDestination '${startDestination.id}' has no registered screen"
        }
        check(limits.maxConcurrentOperations > 0 && limits.dedupWindow > 0) { "limits must be positive" }
    }
}
