package io.adar.contracts

import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.JsonElement

public enum class IntentComplexity { SIMPLE, AMBIGUOUS, COMPLEX }

/** Decided by the screen, deterministically: does this event need interpretation? */
public sealed interface EventClass {
    public data object Deterministic : EventClass

    public data class Intent(
        val complexity: IntentComplexity = IntentComplexity.SIMPLE,
        /** The most sensitive class of data the intent involves. */
        val privacy: DataClassification = DataClassification.PERSONAL,
    ) : EventClass
}

/** Cloud use is off unless the application turns it on. */
public data class CloudPolicy(
    val enabled: Boolean = false,
    val maxClassification: DataClassification = DataClassification.INTERNAL,
)

/** Everything a strategy may know. Filter it with adar-context before it reaches any model. */
public data class ADARContext(
    val application: ApplicationContext,
    val navigation: NavigationContext,
    val screen: ScreenContext?,
    val interaction: InteractionContext,
)

public data class ApplicationContext(
    val applicationId: String,
    val lifecycle: AppLifecycle,
    val connectivity: Connectivity,
    val authenticated: Boolean,
    val permissions: Set<String>,
    val localeTag: String,
)

public data class NavigationContext(
    val current: Destination?,
    val backStackIds: List<String>,
    val agentDestinations: List<SchemaRef>,
)

public data class ScreenContext(
    val instanceId: String,
    val screenId: String,
    val revision: Long,
    val state: JsonElement,
    val stateSchema: SerialDescriptor,
    /** Events a proposal may emit on this screen. */
    val agentEvents: List<SchemaRef>,
)

public data class InteractionContext(
    val correlationId: String,
    val trigger: ADAREventEnvelope,
    val triggerSchema: SerialDescriptor,
    /** 0 for the first proposal; higher after capability results. */
    val step: Int,
    val priorSteps: List<InteractionStep>,
)

public data class InteractionStep(
    val capabilityId: String,
    val succeeded: Boolean,
    val result: JsonElement?,
    val resultSchema: SerialDescriptor?,
    val error: ADARError?,
)

/** A destination id or event serial name, with its shape and, for a model, what it is for. */
public data class SchemaRef(val id: String, val schema: SerialDescriptor, val description: String? = null)

/** Proposes commands for an intent. It never executes them. */
public interface ExecutionStrategy {
    public val kind: StrategyKind

    public suspend fun isAvailable(): Boolean = true

    /** Must not throw except for cancellation. */
    public suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult
}

public sealed interface ExecutionResult {
    public data class Proposal(val commands: List<ADARCommand>, val decision: DecisionRecord?) : ExecutionResult
    public data class Failed(val error: ADARError, val decision: DecisionRecord?) : ExecutionResult
}

/** Diagnostic record of a model decision, without the prompt or raw context. */
@Serializable
public data class DecisionRecord(
    val strategy: StrategyKind,
    val providerId: String?,
    val modelVersion: String?,
    val templateId: String?,
    val templateVersion: Int?,
    /** SHA-256 of the sanitized context. */
    val contextRef: String?,
    val response: JsonElement?,
    val latencyMillis: Long,
)
