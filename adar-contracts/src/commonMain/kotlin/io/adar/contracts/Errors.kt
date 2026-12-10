package io.adar.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public enum class CancellationScope { UI, BUSINESS }

@Serializable
public enum class DenialReason {
    UNKNOWN_CAPABILITY, NOT_AUTHENTICATED, REAUTH_REQUIRED, MISSING_PERMISSION, SESSION_INVALID,
    AGENT_NOT_ALLOWED, AUTHORIZER_DENIED, CONFIRMATION_DECLINED, DESTINATION_NOT_REGISTERED,
}

@Serializable
public sealed interface ADARError {
    public val retryable: Boolean

    @Serializable @SerialName("inferenceUnavailable")
    public data class InferenceUnavailable(val providerId: String?, val reason: String, override val retryable: Boolean = false) : ADARError

    @Serializable @SerialName("invalidModelOutput")
    public data class InvalidModelOutput(val providerId: String?, val violations: List<String>, override val retryable: Boolean = false) : ADARError

    @Serializable @SerialName("capabilityFailed")
    public data class CapabilityExecutionFailed(val capabilityId: String, val code: String, override val retryable: Boolean) : ADARError

    @Serializable @SerialName("unauthorized")
    public data class UnauthorizedOperation(val subject: String, val reason: DenialReason, override val retryable: Boolean = false) : ADARError

    @Serializable @SerialName("stale")
    public data class StaleStateUpdate(val instanceId: String, val expectedRevision: Long, val actualRevision: Long, override val retryable: Boolean = false) : ADARError

    @Serializable @SerialName("timeout")
    public data class ExecutionTimeout(val operation: String, val timeoutMillis: Long, val outcomeUnknown: Boolean, override val retryable: Boolean = !outcomeUnknown) : ADARError

    @Serializable @SerialName("cancelled")
    public data class OperationCancelled(val correlationId: String, val scope: CancellationScope, override val retryable: Boolean = false) : ADARError

    @Serializable @SerialName("unsupported")
    public data class UnsupportedEvent(val eventType: String, val route: String?, override val retryable: Boolean = false) : ADARError

    @Serializable @SerialName("network")
    public data class NetworkUnavailable(override val retryable: Boolean = true) : ADARError

    @Serializable @SerialName("schema")
    public data class SchemaValidationFailed(val schema: String, val detail: String, override val retryable: Boolean = false) : ADARError
}

/**
 * The error without free text. Validation messages are written by applications and may quote what the
 * user typed, so they are removed before an error reaches telemetry.
 */
public fun ADARError.withoutDetail(): ADARError =
    if (this is ADARError.SchemaValidationFailed) copy(detail = "") else this

public class ADARException(public val error: ADARError) : Exception(error.toString())

@Serializable
public enum class StrategyKind { DETERMINISTIC, LOCAL_AGENT, CLOUD_AGENT, HYBRID_AGENT }

@Serializable
public enum class InteractionOutcome { COMPLETED, FAILED, CANCELLED, REJECTED }

@Serializable
public data class ADARExecutionResult(
    val correlationId: String,
    val outcome: InteractionOutcome,
    val strategy: StrategyKind?,
    val commandCount: Int,
    val errors: List<ADARError>,
    val durationMillis: Long,
)
