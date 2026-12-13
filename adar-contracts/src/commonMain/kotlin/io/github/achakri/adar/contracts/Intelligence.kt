package io.github.achakri.adar.contracts

import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.JsonElement

/** The screen's judgement of an intent, used by routing. */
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

/** Application facts a strategy may use. */
public data class ApplicationContext(
    val applicationId: String,
    val lifecycle: AppLifecycle,
    val connectivity: Connectivity,
    val authenticated: Boolean,
    val permissions: Set<String>,
    val localeTag: String,
)

/** Where the user is, and which screens a proposal may open. */
public data class NavigationContext(
    val current: Destination?,
    val backStackIds: List<String>,
    val agentDestinations: List<SchemaRef>,
)

/** The screen that received the intent. */
public data class ScreenContext(
    val instanceId: String,
    val screenId: String,
    val revision: Long,
    val state: JsonElement,
    val stateSchema: SerialDescriptor,
    /** Events a proposal may emit on this screen. */
    val agentEvents: List<SchemaRef>,
)

/** The intent being handled and what has happened so far. */
public data class InteractionContext(
    val correlationId: String,
    val trigger: ADAREventEnvelope,
    val triggerSchema: SerialDescriptor,
    /** 0 for the first proposal; higher after capability results. */
    val step: Int,
    val priorSteps: List<InteractionStep>,
    /** A bounded agent loop (ADR-0024): results reach the model as a status, plus what a capability declares safe. */
    val loop: Boolean = false,
)

/** How one capability call ended, as a closed set a model can be told without any message text (ADR-0024). */
public enum class StepStatus { OK, DENIED, DECLINED, INVALID, FAILED, TIMED_OUT, CANCELLED, REFUSED_REPEAT }

/** The outcome of one capability within an interaction. */
public data class InteractionStep(
    val capabilityId: String,
    val succeeded: Boolean,
    val result: JsonElement?,
    val resultSchema: SerialDescriptor?,
    val error: ADARError?,
    /** The proposal this call came from; 0 for the first. */
    val step: Int = 0,
    val status: StepStatus = if (succeeded) StepStatus.OK else StepStatus.FAILED,
    /** A short code from a fixed list, never a message or any data. */
    val code: String? = null,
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

/** A strategy's answer: commands it proposes, or a failure. */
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
