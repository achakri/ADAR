@file:OptIn(InternalADARApi::class, ExperimentalADARLoop::class)

package io.github.achakri.adar.runtime.internal

import io.github.achakri.adar.contracts.InternalADARApi
import io.github.achakri.adar.capabilities.AgentExposure
import io.github.achakri.adar.capabilities.Capability
import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.CapabilityRegistry
import io.github.achakri.adar.capabilities.CommandOrigin
import io.github.achakri.adar.contracts.ADARBuiltInEffect
import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ExperimentalADARLoop
import io.github.achakri.adar.runtime.SessionApprovals
import io.github.achakri.adar.security.AgentStepContext
import io.github.achakri.adar.contracts.sha256Hex
import kotlinx.serialization.KSerializer
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.CancellationScope
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.OperationPhase
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.observability.TelemetryEvent
import io.github.achakri.adar.security.PolicyDecision
import io.github.achakri.adar.security.PolicyEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration

/** Code of a failure after which the side effect may or may not have happened. */
internal const val OUTCOME_UNKNOWN_CODE: String = "outcome_unknown"

internal class CommandRequest(
    val command: ADARCommand.Invoke,
    val correlationId: String,
    /** Position among the commands of one transition. */
    val index: Int,
    /** Session epoch when the command was produced. */
    val epoch: Long,
    val origin: CommandOrigin = CommandOrigin.REDUCER,
    /** The intent this command belongs to, if any. */
    val interaction: Long? = null,
    /**
     * What generated keys are built from. Usually the correlation id, so a retry keeps its key; each
     * delivery of a stream has its own, or later values would be taken for repeats of the first.
     */
    val keyScope: String = correlationId,
    /** The loop has shown the model free text from a result, so nothing is skipped on its account (ADR-0024). */
    val agentTainted: Boolean = false,
)

/** How a running command reports back to whoever tracks it. */
internal interface ExecutionControl {
    fun requestConfirmation(effect: ADARBuiltInEffect.ConfirmationRequired)

    /** Claims the right to run. False when the command was cancelled first. */
    fun tryStartExecuting(): Boolean
}

private data class IdempotencyKey(val subject: String?, val capabilityId: String, val key: String)

private class IdempotentCall(
    val input: JsonElement,
    val result: CompletableDeferred<CapabilityResult<Any?>> = CompletableDeferred(),
    var completedAtMillis: Long? = null,
)

/** The governance pipeline of ARCHITECTURE section 8. Every command goes through it, in order. */
internal class ExecutionManager(
    private val registry: CapabilityRegistry,
    private val policy: PolicyEngine,
    private val environment: Environment,
    maxConcurrent: Int,
    private val confirmationTimeout: Duration,
    private val idempotencyTtl: Duration,
    /** Bounded agent loop limits are set: what a model proposes is confirmed per step (ADR-0024). */
    private val loopMode: Boolean = false,
    private val approvals: SessionApprovals = SessionApprovals(),
) {
    private val permits = Semaphore(maxConcurrent)
    private val confirmations = MutableStateFlow<Map<String, CompletableDeferred<Boolean>>>(emptyMap())

    /** Confirmations whose dialog may offer "allow for this session", and the capability each is for. */
    private val grantable = MutableStateFlow<Map<String, String>>(emptyMap())
    private val mutex = Mutex()
    private val calls = HashMap<IdempotencyKey, IdempotentCall>()

    fun sideEffectOf(capabilityId: String): SideEffect? = registry.descriptor(capabilityId)?.sideEffect

    /**
     * Identifies a call by capability and arguments, so a repeat is a repeat however the model spelled it.
     * The arguments are decoded and written out again by their own serializer. Null when they do not decode.
     */
    fun fingerprint(command: ADARCommand.Invoke): String? {
        val descriptor = registry.descriptor(command.capabilityId) ?: return null
        @Suppress("UNCHECKED_CAST")
        val serializer = descriptor.key.input as KSerializer<Any?>
        return try {
            val typed = ADARProtocol.json.decodeFromJsonElement(serializer, command.input)
            command.capabilityId + ":" + sha256Hex(ADARProtocol.json.encodeToString(serializer, typed))
        } catch (e: IllegalArgumentException) { // includes SerializationException
            null
        }
    }

    fun descriptorOf(capabilityId: String): CapabilityDescriptor<*, *>? = registry.descriptor(capabilityId)

    /** Whether a proposal may name this command: the capability is offered and the input decodes. */
    fun isProposable(command: ADARCommand.Invoke): Boolean {
        val descriptor = registry.descriptor(command.capabilityId) ?: return false
        if (descriptor.agentExposure != AgentExposure.PROPOSABLE) return false
        if (command.inputVersion != descriptor.key.version) return false
        return try {
            ADARProtocol.json.decodeFromJsonElement(descriptor.key.input, command.input)
            true
        } catch (e: IllegalArgumentException) { // includes SerializationException
            false
        }
    }

    fun resolveConfirmation(confirmationId: String, approved: Boolean, allowForSession: Boolean = false) {
        val answer = confirmations.value[confirmationId] ?: return
        if (approved && allowForSession) grantable.value[confirmationId]?.let { approvals.grant(it) }
        answer.complete(approved)
    }

    /** Forgets finished results; calls still in flight are left to complete. */
    suspend fun clearCompleted() {
        mutex.withLock { calls.entries.removeAll { it.value.completedAtMillis != null } }
    }

    suspend fun execute(request: CommandRequest, control: ExecutionControl): CapabilityResult<Any?> {
        val id = request.command.capabilityId
        // 1. Resolve: anything not registered is denied.
        val registered = registry.capability(id)
            ?: return deny(request, ADARError.UnauthorizedOperation(id, DenialReason.UNKNOWN_CAPABILITY))
        @Suppress("UNCHECKED_CAST")
        val capability = registered as Capability<Any?, Any?>
        val descriptor = capability.descriptor

        // 3. Authorize, before looking at the input or bothering the user.
        val decision = authorize(descriptor, request)
        if (decision is PolicyDecision.Deny) return deny(request, decision.error)

        // 4 and 5. Input schema, then domain constraints.
        val payload = if (request.command.inputVersion == descriptor.key.version) {
            request.command.input
        } else {
            descriptor.inputMigration
                ?.upgraded(request.command.inputVersion, descriptor.key.version, request.command.input)
                ?: return invalid(request, "input version mismatch")
        }
        val input = try {
            ADARProtocol.json.decodeFromJsonElement(descriptor.key.input, payload)
        } catch (e: IllegalArgumentException) { // includes SerializationException
            return invalid(request, "input does not decode")
        }
        val violations = try {
            capability.validate(input)
        } catch (e: Exception) {
            return failed(id, descriptor.sideEffect, executed = false)
        }
        if (violations.isNotEmpty()) return invalid(request, violations.joinToString())

        val needsConfirmation = decision is PolicyDecision.RequireConfirmation
        if (descriptor.sideEffect == SideEffect.READ_ONLY) {
            if (needsConfirmation) confirm(capability, input, request, control)?.let { return it }
            return withRetries(capability, input, request, control)
        }

        // 6. Idempotency.
        // A model never chooses keys. Its proposals get one from the runtime, and financial ones are
        // still confirmed by the user every time.
        val key = request.command.idempotencyKey
            ?: if (request.origin == CommandOrigin.AGENT) {
                // From the arguments, not the position: the same change proposed twice is one change.
                "agent:${request.keyScope}:$id:${argumentsHash(descriptor, input)}"
            } else if (descriptor.sideEffect == SideEffect.FINANCIAL_OR_IRREVERSIBLE) {
                return invalid(request, "an explicit idempotency key is required")
            } else {
                "${request.keyScope}:$id:${request.index}"
            }
        return once(IdempotencyKey(subject(), id, key), request, control) {
            // 7. Confirmation, then 9. execute exactly once.
            val refused = if (needsConfirmation) confirm(capability, input, request, control) else null
            refused ?: attempt(capability, input, request.copyKey(key), control, 1)
        }
    }

    private fun argumentsHash(descriptor: CapabilityDescriptor<*, *>, input: Any?): String {
        @Suppress("UNCHECKED_CAST")
        val serializer = descriptor.key.input as KSerializer<Any?>
        return sha256Hex(ADARProtocol.json.encodeToString(serializer, input))
    }

    private fun CommandRequest.copyKey(key: String) =
        CommandRequest(command.copy(idempotencyKey = key), correlationId, index, epoch, origin, interaction, keyScope, agentTainted)

    private fun subject(): String? = (environment.session() as? ADARSession.Authenticated)?.subjectRef

    private fun authorize(descriptor: CapabilityDescriptor<*, *>, request: CommandRequest): PolicyDecision {
        val session = environment.session()
        val step = if (loopMode && request.origin == CommandOrigin.AGENT) {
            AgentStepContext(
                autoApproved = descriptor.agentAutoApprovable && descriptor.sideEffect == SideEffect.REVERSIBLE &&
                    !request.agentTainted && descriptor.id in approvals.granted.value,
            )
        } else {
            null
        }
        return policy.authorize(descriptor, request.origin, session, session.epoch, request.epoch, step)
    }

    /** Null when the user approved and the session still allows it. */
    private suspend fun confirm(
        capability: Capability<Any?, Any?>,
        input: Any?,
        request: CommandRequest,
        control: ExecutionControl,
    ): CapabilityResult.Failure? {
        val descriptor = capability.descriptor
        val summary = try {
            capability.confirmationSummary(input)
        } catch (e: Exception) {
            return failed(descriptor.id, descriptor.sideEffect, executed = false)
        }
        val confirmationId = environment.ids.next()
        val answer = CompletableDeferred<Boolean>()
        confirmations.update { it + (confirmationId to answer) }
        val inLoop = loopMode && request.origin == CommandOrigin.AGENT
        val canAllow = inLoop && descriptor.agentAutoApprovable && descriptor.sideEffect == SideEffect.REVERSIBLE &&
            !request.agentTainted
        if (canAllow) grantable.update { it + (confirmationId to descriptor.id) }
        val approved = try {
            control.requestConfirmation(
                ADARBuiltInEffect.ConfirmationRequired(
                    confirmationId, descriptor.id, descriptor.sideEffect, summary,
                    step = if (inLoop) request.index / 10 else null,
                    canAllowForSession = canAllow,
                ),
            )
            withTimeoutOrNull(confirmationTimeout) { answer.await() }
        } finally {
            confirmations.update { it - confirmationId }
            grantable.update { it - confirmationId }
        }
        return when (approved) {
            null -> CapabilityResult.Failure(
                ADARError.OperationCancelled(request.correlationId, CancellationScope.BUSINESS),
            )
            false -> deny(request, ADARError.UnauthorizedOperation(descriptor.id, DenialReason.CONFIRMATION_DECLINED))
            // The session may have changed while the dialog was open.
            true -> (authorize(descriptor, request) as? PolicyDecision.Deny)?.let { deny(request, it.error) }
        }
    }

    /** Runs [block] for the first caller of [key]; later callers share its result. Only successes are kept. */
    private suspend fun once(
        key: IdempotencyKey,
        request: CommandRequest,
        control: ExecutionControl,
        block: suspend () -> CapabilityResult<Any?>,
    ): CapabilityResult<Any?> {
        var primary = false
        val call = mutex.withLock {
            val now = environment.clock.nowMillis()
            calls.entries.removeAll { entry ->
                entry.value.completedAtMillis?.let { now - it >= idempotencyTtl.inWholeMilliseconds } == true
            }
            calls.getOrPut(key) {
                primary = true
                IdempotentCall(request.command.input)
            }
        }
        if (!primary) {
            if (call.input != request.command.input) {
                return invalid(request, "idempotency key reused with different input")
            }
            // A joiner cannot cancel work it does not own.
            if (!control.tryStartExecuting()) return cancelled(request)
            return call.result.await()
        }
        var result: CapabilityResult<Any?> = cancelled(request)
        try {
            result = block()
        } finally {
            // NonCancellable so waiters are released even when this coroutine is cancelled.
            withContext(NonCancellable) {
                mutex.withLock {
                    // Failures may be retried with the same key; the backend stays authoritative.
                    if (result is CapabilityResult.Success) {
                        call.completedAtMillis = environment.clock.nowMillis()
                    } else {
                        calls.remove(key)
                    }
                }
            }
            call.result.complete(result)
        }
        return result
    }

    private suspend fun withRetries(
        capability: Capability<Any?, Any?>,
        input: Any?,
        request: CommandRequest,
        control: ExecutionControl,
    ): CapabilityResult<Any?> {
        val retry = capability.descriptor.retry
        var wait = retry.initialDelay
        var number = 1
        while (true) {
            val result = attempt(capability, input, request, control, number)
            val retryable = result is CapabilityResult.Failure && result.error.retryable
            if (!retryable || number >= retry.maxAttempts) return result
            delay(wait)
            wait *= retry.multiplier
            number++
        }
    }

    private suspend fun attempt(
        capability: Capability<Any?, Any?>,
        input: Any?,
        request: CommandRequest,
        control: ExecutionControl,
        number: Int,
    ): CapabilityResult<Any?> = permits.withPermit {
        val descriptor = capability.descriptor
        // Waiting for a permit or between retries, the session may have expired or changed.
        val session = environment.session()
        val epoch = if (descriptor.sideEffect == SideEffect.READ_ONLY) session.epoch else request.epoch
        val now = policy.authorize(descriptor, request.origin, session, session.epoch, epoch)
        if (now is PolicyDecision.Deny) return@withPermit deny(request, now.error)
        if (!control.tryStartExecuting()) return@withPermit cancelled(request)
        val id = descriptor.id
        val sideEffect = descriptor.sideEffect
        val context = CapabilityContext(
            request.correlationId, request.command.idempotencyKey, request.origin, request.epoch, number,
        )
        // 8. Audit before.
        environment.record {
            TelemetryEvent.AuthorizationDecided(it, request.correlationId, id, request.origin.name, true, null)
        }
        val started = environment.clock.nowMillis()
        val result = try {
            withTimeoutOrNull(descriptor.timeout) { checked(capability, capability.execute(input, context)) }
                ?: CapabilityResult.Failure(
                    ADARError.ExecutionTimeout(
                        id, descriptor.timeout.inWholeMilliseconds, outcomeUnknown = sideEffect != SideEffect.READ_ONLY,
                    ),
                )
        } catch (e: CancellationException) {
            // Rethrow only when this job was cancelled; a capability's own timeout is a failure.
            currentCoroutineContext().ensureActive()
            failed(id, sideEffect, executed = true)
        } catch (e: Exception) {
            failed(id, sideEffect, executed = true)
        }
        // 11. Audit after.
        environment.record {
            TelemetryEvent.CapabilityCompleted(
                it, request.correlationId, id, number, it - started, result is CapabilityResult.Success, sideEffect,
            )
        }
        result
    }

    /** 10. Result validation: the output must be encodable by the declared serializer. */
    private fun checked(capability: Capability<Any?, Any?>, result: CapabilityResult<Any?>): CapabilityResult<Any?> {
        if (result is CapabilityResult.Success) {
            try {
                ADARProtocol.json.encodeToJsonElement(capability.descriptor.key.output, result.value)
            } catch (e: Exception) {
                val descriptor = capability.descriptor
                return if (descriptor.sideEffect == SideEffect.READ_ONLY) {
                    // Audited by the completion event that follows.
                    CapabilityResult.Failure(
                        ADARError.SchemaValidationFailed(descriptor.id, "output does not match its schema"),
                    )
                } else {
                    failed(descriptor.id, descriptor.sideEffect, executed = true)
                }
            }
        }
        return result
    }

    private fun deny(request: CommandRequest, error: ADARError.UnauthorizedOperation): CapabilityResult.Failure {
        environment.record {
            TelemetryEvent.AuthorizationDecided(
                it, request.correlationId, error.subject, request.origin.name, false, error.reason,
            )
        }
        return CapabilityResult.Failure(error)
    }

    private fun cancelled(request: CommandRequest) = CapabilityResult.Failure(
        ADARError.OperationCancelled(request.correlationId, CancellationScope.BUSINESS),
    )

    /** A refused call is part of the audit trail; telemetry drops the detail. */
    private fun invalid(request: CommandRequest, detail: String): CapabilityResult.Failure {
        val error = ADARError.SchemaValidationFailed(request.command.capabilityId, detail)
        environment.record { TelemetryEvent.ExecutionFailed(it, request.correlationId, error) }
        return CapabilityResult.Failure(error)
    }

    private fun failed(capabilityId: String, sideEffect: SideEffect, executed: Boolean) = CapabilityResult.Failure(
        ADARError.CapabilityExecutionFailed(
            capabilityId,
            if (executed && sideEffect != SideEffect.READ_ONLY) OUTCOME_UNKNOWN_CODE else "exception",
            retryable = false,
        ),
    )
}

internal fun operationPhaseOf(result: CapabilityResult<Any?>): OperationPhase = when (result) {
    is CapabilityResult.Success -> OperationPhase.SUCCEEDED
    is CapabilityResult.Failure -> {
        val error = result.error
        val unknown = (error is ADARError.ExecutionTimeout && error.outcomeUnknown) ||
            (error is ADARError.CapabilityExecutionFailed && error.code == OUTCOME_UNKNOWN_CODE)
        if (unknown) OperationPhase.OUTCOME_UNKNOWN else OperationPhase.FAILED
    }
}
