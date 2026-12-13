package io.github.achakri.adar.capabilities

import io.github.achakri.adar.contracts.SchemaMigration
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.AuthRequirement
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.SideEffect
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** When the user is asked before a capability runs. */
public enum class ConfirmationRequirement { NEVER, WHEN_AGENT_INITIATED, ALWAYS }

/** Whether a model may propose a capability. The default is [HIDDEN]. */
public enum class AgentExposure { HIDDEN, PROPOSABLE }

/** What is recorded about each invocation. */
public enum class AuditPolicy { NONE, METADATA, METADATA_WITH_REDACTED_INPUT }

/** Who asked: application code ([REDUCER]) or a model proposal ([AGENT]). */
public enum class CommandOrigin { REDUCER, AGENT }

/** Automatic retries, allowed for read-only capabilities only. */
public data class RetryPolicy(
    val maxAttempts: Int = 1,
    val initialDelay: Duration = 200.milliseconds,
    val multiplier: Double = 2.0,
) {
    public companion object {
        public val None: RetryPolicy = RetryPolicy()
    }
}

private fun defaultConfirmation(sideEffect: SideEffect): ConfirmationRequirement = when (sideEffect) {
    SideEffect.FINANCIAL_OR_IRREVERSIBLE -> ConfirmationRequirement.ALWAYS
    SideEffect.SENSITIVE -> ConfirmationRequirement.WHEN_AGENT_INITIATED
    else -> ConfirmationRequirement.NEVER
}

/** A deliberately small view of a result, written by the app, for a model to read. */
public class AgentResultView<O, V>(
    public val serializer: KSerializer<V>,
    public val project: (O) -> V,
)

/** Everything the runtime needs to know to govern a capability. Defaults fail closed. */
public class CapabilityDescriptor<I, O>(
    public val key: CapabilityKey<I, O>,
    public val description: String,
    public val sideEffect: SideEffect,
    public val access: AccessRequirement = AccessRequirement(AuthRequirement.AUTHENTICATED),
    public val confirmation: ConfirmationRequirement = defaultConfirmation(sideEffect),
    public val timeout: Duration = 10.seconds,
    public val retry: RetryPolicy = RetryPolicy.None,
    public val audit: AuditPolicy = AuditPolicy.METADATA,
    public val agentExposure: AgentExposure = AgentExposure.HIDDEN,
    /** Accepts input written for an older [CapabilityKey.version]. Model proposals must be current. */
    public val inputMigration: SchemaMigration? = null,
    /**
     * In a bounded agent loop (ADR-0024) a model's reversible change is confirmed each time, unless the user
     * allowed this capability for the session in the confirmation dialog. Only [SideEffect.REVERSIBLE]
     * capabilities may be marked, and a loop that has seen free text from a result never skips confirmation.
     */
    public val agentAutoApprovable: Boolean = false,
    /**
     * What a model may see of this capability's result inside a bounded agent loop (ADR-0024). Without one it
     * sees only that the call succeeded. Keep it small, mark fields with `@Classified`, and leave out free text
     * written by other people: anything in it could be an instruction aimed at the model.
     */
    public val agentResult: AgentResultView<O, *>? = null,
) {
    public val id: String get() = key.id
    public val inputSchema: SerialDescriptor get() = key.input.descriptor
    public val outputSchema: SerialDescriptor get() = key.output.descriptor

    init {
        require(sideEffect != SideEffect.FINANCIAL_OR_IRREVERSIBLE || confirmation == ConfirmationRequirement.ALWAYS) {
            "${key.id}: financial or irreversible capabilities must always require confirmation"
        }
        require(retry.maxAttempts == 1 || sideEffect == SideEffect.READ_ONLY) {
            "${key.id}: only read-only capabilities may declare retries"
        }
        require(!agentAutoApprovable || sideEffect == SideEffect.REVERSIBLE) {
            "${key.id}: only reversible capabilities may be auto-approvable"
        }
        require(inputMigration == null || inputMigration.oldestSupported < key.version) {
            "${key.id}: nothing older than version ${key.version} to migrate from"
        }
    }
}

/** Facts about one invocation, including the idempotency key to pass to your server. */
public data class CapabilityContext(
    val correlationId: String,
    val idempotencyKey: String?,
    val origin: CommandOrigin,
    val sessionEpoch: Long,
    val attempt: Int,
)

/** The only bridge from ADAR into the application's domain layer. */
public interface Capability<I, O> {
    public val descriptor: CapabilityDescriptor<I, O>

    /** Domain constraints. Pure. An empty list means valid. */
    public fun validate(input: I): List<String> = emptyList()

    /** Confirmation text built from validated input, never from model text. */
    public fun confirmationSummary(input: I): String = descriptor.description

    /** Return [CapabilityResult.Failure] for expected failures instead of throwing. */
    public suspend fun execute(input: I, context: CapabilityContext): CapabilityResult<O>
}

/** A group of related capabilities, registered together. */
public interface CapabilityProvider {
    public val capabilities: List<Capability<*, *>>
}

/** Read-only view of what exists; it offers no way to execute. */
public interface CapabilityCatalog {
    public val descriptors: List<CapabilityDescriptor<*, *>>
    public fun descriptor(id: String): CapabilityDescriptor<*, *>?
}

/** The capabilities an application registered. Ids are unique. */
public class CapabilityRegistry(capabilities: Collection<Capability<*, *>>) : CapabilityCatalog {
    private val byId: Map<String, Capability<*, *>> = buildMap {
        capabilities.forEach {
            require(put(it.descriptor.id, it) == null) { "Duplicate capability id '${it.descriptor.id}'" }
        }
    }

    override val descriptors: List<CapabilityDescriptor<*, *>> = byId.values.map { it.descriptor }
    override fun descriptor(id: String): CapabilityDescriptor<*, *>? = byId[id]?.descriptor
    public fun capability(id: String): Capability<*, *>? = byId[id]
}

/**
 * A live, read-only source. [open] must be safe to call again at any time: the runtime closes and
 * reopens streams as screens hide and return. Each value must be complete in itself, because a slow
 * screen skips to the latest one. Emit something, usually the current value, within the descriptor's
 * timeout, or the stream fails.
 */
public interface StreamCapability<I, O> {
    /** Must be read-only, hidden from models and without confirmation. */
    public val descriptor: CapabilityDescriptor<I, O>

    /** Domain constraints. Pure. An empty list means valid. */
    public fun validate(input: I): List<String> = emptyList()

    /** A cold flow. [CapabilityResult.Failure] ends the stream. */
    public fun open(input: I, context: CapabilityContext): Flow<CapabilityResult<O>>
}
