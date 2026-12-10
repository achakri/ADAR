package io.adar.runtime

import io.adar.capabilities.CapabilityCatalog
import io.adar.contracts.ADARClock
import io.adar.contracts.ADARCommand
import io.adar.contracts.ADARContext
import io.adar.contracts.ADARError
import io.adar.contracts.ADAREventEnvelope
import io.adar.contracts.CloudPolicy
import io.adar.contracts.ExecutionResult
import io.adar.contracts.ExecutionStrategy
import io.adar.contracts.StrategyKind
import io.adar.security.DeviceTier
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What routing knows: cloud policy, device tier, timeouts and the cloud budget. */
public data class RoutingConfig(
    val cloudPolicy: CloudPolicy = CloudPolicy(),
    val deviceTier: DeviceTier = DeviceTier.STANDARD,
    val localTimeout: Duration = 2.seconds,
    val cloudTimeout: Duration = 8.seconds,
    val maxCloudCallsPerSession: Int = 50,
)

/** What a strategy add-on may use. It offers no way to execute anything. */
public class StrategyEnvironment internal constructor(
    public val catalog: CapabilityCatalog,
    public val clock: ADARClock,
)

/** Application code that handles an intent without a model. */
public fun interface IntentRule {
    /** Commands if this rule handles the intent, else null. Pure, no I/O. */
    public fun match(event: ADAREventEnvelope, context: ADARContext): List<ADARCommand>?
}

/** The end of every routing chain, so every intent has a defined outcome without AI. */
public class DeterministicStrategy(private val rules: List<IntentRule>) : ExecutionStrategy {
    override val kind: StrategyKind get() = StrategyKind.DETERMINISTIC

    override suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult =
        rules.firstNotNullOfOrNull { it.match(event, context) }
            ?.let { ExecutionResult.Proposal(it, null) }
            ?: ExecutionResult.Failed(ADARError.UnsupportedEvent(event.eventType, event.route), null)
}
