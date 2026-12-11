package io.github.achakri.adar.sample

import io.github.achakri.adar.capabilities.Capability
import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.CapabilityProvider
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.AccessRequirement
import io.github.achakri.adar.contracts.AuthRequirement
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.IdGenerator
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.state.StateProjector
import io.github.achakri.adar.state.StateTransition
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.serializer

@Serializable
data class PaymentRequest(val draftId: String, val amountMinor: Long)

private const val CURRENCY = "EUR"
private const val LIMIT_MINOR = 1_000_000L

/** "12", "12.5" or "12.50" to minor units; null otherwise. */
fun parseAmount(text: String): Long? {
    val match = Regex("""(\d{1,7})(?:[.,](\d{1,2}))?""").matchEntire(text.trim()) ?: return null
    val (units, cents) = match.destructured
    return (units.toLong() * 100 + cents.padEnd(2, '0').toLong()).takeIf { it > 0 }
}

/** The authoritative side: it, not the app, guarantees one payment per idempotency key. */
class FakePaymentBackend(private val latencyMillis: Long = 600) {
    private val accepted = LinkedHashMap<String, PaymentRequest>()
    val submissions: List<PaymentRequest> get() = accepted.values.toList()

    /** Test hook: accept the next payment, then lose the response. */
    var loseNextResponse = false

    suspend fun submit(key: String, request: PaymentRequest): String? {
        delay(latencyMillis)
        val previous = accepted.getOrPut(key) { request }
        if (previous != request) return null
        if (loseNextResponse) {
            loseNextResponse = false
            throw IllegalStateException("connection lost")
        }
        return "ref-$key".take(12)
    }
}

object PaymentKeys {
    val createDraft = CapabilityKey("payment.createDraft", Unit.serializer(), String.serializer())
    val validate = CapabilityKey("payment.validate", PaymentRequest.serializer(), PaymentRequest.serializer())
    val submit = CapabilityKey("payment.submit", PaymentRequest.serializer(), String.serializer())
}

class PaymentCapabilities(backend: FakePaymentBackend, ids: IdGenerator = IdGenerator.Random) : CapabilityProvider {
    private val signedIn = AccessRequirement(AuthRequirement.AUTHENTICATED, setOf(PAYMENT_PERMISSION))

    override val capabilities: List<Capability<*, *>> = listOf(
        object : Capability<Unit, String> {
            override val descriptor = CapabilityDescriptor(
                PaymentKeys.createDraft, "Start a payment", SideEffect.READ_ONLY, signedIn,
            )

            override suspend fun execute(input: Unit, context: CapabilityContext) = CapabilityResult.Success(ids.next())
        },
        object : Capability<PaymentRequest, PaymentRequest> {
            override val descriptor = CapabilityDescriptor(
                PaymentKeys.validate, "Check a payment", SideEffect.READ_ONLY, signedIn,
            )

            override fun validate(input: PaymentRequest) =
                if (input.amountMinor in 1..LIMIT_MINOR) emptyList() else listOf("amount outside the allowed range")

            override suspend fun execute(input: PaymentRequest, context: CapabilityContext) =
                CapabilityResult.Success(input)
        },
        object : Capability<PaymentRequest, String> {
            override val descriptor = CapabilityDescriptor(
                PaymentKeys.submit, "Send a payment", SideEffect.FINANCIAL_OR_IRREVERSIBLE, signedIn,
            )

            override fun validate(input: PaymentRequest) =
                if (input.amountMinor in 1..LIMIT_MINOR) emptyList() else listOf("amount outside the allowed range")

            override fun confirmationSummary(input: PaymentRequest) =
                "Pay ${Money(input.amountMinor, CURRENCY).formatted}"

            override suspend fun execute(input: PaymentRequest, context: CapabilityContext): CapabilityResult<String> {
                val key = checkNotNull(context.idempotencyKey)
                return backend.submit(key, input)?.let { CapabilityResult.Success(it) }
                    ?: CapabilityResult.Failure(
                        ADARError.CapabilityExecutionFailed(descriptor.id, "key_conflict", retryable = false),
                    )
            }
        },
    )
}

// ---- payment screen ----

val PaymentDestination = DestinationKey("payment", Unit.serializer())

@Serializable
data class PaymentState(
    /** The idempotency key: one per payment the user intends to make. */
    val draftId: String? = null,
    val amountText: String = "",
    /** Not persisted: whatever was running died with the process. */
    @Transient val busy: Boolean = false,
    /** Set when the outcome is unknown: only the very same payment may be retried. */
    val amountLocked: Boolean = false,
    val receipt: String? = null,
    val message: String? = null,
) : ADARScreenState {
    val canEdit: Boolean get() = !busy && !amountLocked && receipt == null
    val canPay: Boolean get() = !busy && receipt == null && draftId != null
}

@Serializable
enum class PaymentProblem { INVALID, DECLINED, UNKNOWN_OUTCOME, FAILED }

@Serializable
sealed class PaymentEvent : ADARScreenEvent {
    @Serializable @SerialName("payment.appeared") data object Appeared : PaymentEvent()
    @Serializable @SerialName("payment.amountChanged") data class AmountChanged(val text: String) : PaymentEvent()
    @Serializable @SerialName("payment.pay") data object Pay : PaymentEvent()
    @Serializable @SerialName("payment.draftCreated") data class DraftCreated(val draftId: String) : PaymentEvent()
    @Serializable @SerialName("payment.validated") data class Validated(val request: PaymentRequest) : PaymentEvent()
    @Serializable @SerialName("payment.paid") data class Paid(val receipt: String) : PaymentEvent()
    @Serializable @SerialName("payment.failed") data class Failed(val problem: PaymentProblem) : PaymentEvent()
}

val PaymentReducer = StateProjector<PaymentState, PaymentEvent> { state, event ->
    when (event) {
        PaymentEvent.Appeared ->
            if (state.draftId == null) {
                StateTransition(
                    state,
                    commands = listOf(PaymentKeys.createDraft.command(Unit, supersedeKey = "payment.draft")),
                )
            } else {
                StateTransition(state)
            }
        is PaymentEvent.AmountChanged ->
            StateTransition(if (state.canEdit) state.copy(amountText = event.text, message = null) else state)
        PaymentEvent.Pay -> {
            val draft = state.draftId
            val amount = parseAmount(state.amountText)
            when {
                // Repeated taps while a payment is in progress do nothing.
                !state.canPay || draft == null -> StateTransition(state)
                amount == null -> StateTransition(state.copy(message = "Enter an amount"))
                else -> StateTransition(
                    state.copy(busy = true, message = null),
                    commands = listOf(PaymentKeys.validate.command(PaymentRequest(draft, amount))),
                )
            }
        }
        is PaymentEvent.DraftCreated -> StateTransition(state.copy(draftId = state.draftId ?: event.draftId))
        is PaymentEvent.Validated -> StateTransition(
            state,
            commands = listOf(PaymentKeys.submit.command(event.request, idempotencyKey = event.request.draftId)),
        )
        is PaymentEvent.Paid -> StateTransition(state.copy(busy = false, receipt = event.receipt, message = "Payment sent"))
        is PaymentEvent.Failed -> StateTransition(
            state.copy(
                busy = false,
                amountLocked = state.amountLocked || event.problem == PaymentProblem.UNKNOWN_OUTCOME,
                message = when (event.problem) {
                    PaymentProblem.INVALID -> "That amount is not allowed"
                    PaymentProblem.DECLINED -> "Payment not sent"
                    PaymentProblem.UNKNOWN_OUTCOME -> "We could not confirm the result. Retrying is safe."
                    PaymentProblem.FAILED -> "Payment failed"
                },
            ),
        )
    }
}

fun paymentProblem(error: ADARError): PaymentProblem = when {
    error is ADARError.SchemaValidationFailed -> PaymentProblem.INVALID
    error is ADARError.OperationCancelled -> PaymentProblem.DECLINED
    error is ADARError.UnauthorizedOperation && error.reason == DenialReason.CONFIRMATION_DECLINED ->
        PaymentProblem.DECLINED
    error is ADARError.ExecutionTimeout && error.outcomeUnknown -> PaymentProblem.UNKNOWN_OUTCOME
    error is ADARError.CapabilityExecutionFailed && error.code == "outcome_unknown" -> PaymentProblem.UNKNOWN_OUTCOME
    else -> PaymentProblem.FAILED
}
