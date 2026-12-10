package io.adar.runtime.internal

import io.adar.capabilities.Capability
import io.adar.capabilities.CapabilityContext
import io.adar.capabilities.CapabilityRegistry
import io.adar.capabilities.CommandOrigin
import io.adar.contracts.ADARCommand
import io.adar.contracts.ADARError
import io.adar.contracts.ADARProtocol
import io.adar.contracts.CapabilityResult
import io.adar.contracts.DenialReason
import io.adar.contracts.SideEffect
import io.adar.observability.TelemetryEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs one capability command through the governance pipeline (ARCHITECTURE section 8).
 * Job tracking, supersede and cancellation belong to the originating screen lane.
 */
internal class ExecutionManager(
    private val registry: CapabilityRegistry,
    private val environment: Environment,
    maxConcurrent: Int,
) {
    private val permits = Semaphore(maxConcurrent)

    suspend fun execute(command: ADARCommand.Invoke, correlationId: String): CapabilityResult<Any?> {
        val id = command.capabilityId
        val capability = registry.capability(id)
            ?: return deny(correlationId, ADARError.UnauthorizedOperation(id, DenialReason.UNKNOWN_CAPABILITY))
        val descriptor = capability.descriptor
        // Phase 1 runs read-only capabilities only; side effects need the Phase 2 policy engine.
        if (descriptor.sideEffect != SideEffect.READ_ONLY) {
            return deny(correlationId, ADARError.UnauthorizedOperation(id, DenialReason.AUTHORIZER_DENIED))
        }
        val session = environment.session()
        accessDenial(id, descriptor.access, session, environment.clock.nowMillis())
            ?.let { return deny(correlationId, it) }
        environment.record {
            TelemetryEvent.AuthorizationDecided(it, correlationId, id, CommandOrigin.REDUCER.name, true, null)
        }
        @Suppress("UNCHECKED_CAST")
        return run(
            capability as Capability<Any?, Any?>,
            command,
            CapabilityContext(correlationId, command.idempotencyKey, CommandOrigin.REDUCER, session.epoch, attempt = 1),
        )
    }

    private suspend fun run(
        capability: Capability<Any?, Any?>,
        command: ADARCommand.Invoke,
        context: CapabilityContext,
    ): CapabilityResult<Any?> {
        val descriptor = capability.descriptor
        val id = descriptor.id
        if (command.inputVersion != descriptor.key.version) return invalid(id, "input version mismatch")
        val input = try {
            ADARProtocol.json.decodeFromJsonElement(descriptor.key.input, command.input)
        } catch (e: IllegalArgumentException) { // includes SerializationException
            return invalid(id, "input does not decode")
        }
        return permits.withPermit {
            val started = environment.clock.nowMillis()
            val result = try {
                val violations = capability.validate(input)
                if (violations.isNotEmpty()) {
                    invalid(id, violations.joinToString())
                } else {
                    withTimeoutOrNull(descriptor.timeout) { checked(capability, capability.execute(input, context)) }
                        ?: CapabilityResult.Failure(
                            ADARError.ExecutionTimeout(id, descriptor.timeout.inWholeMilliseconds, outcomeUnknown = false),
                        )
                }
            } catch (e: CancellationException) {
                // Rethrow only when this job was cancelled; a capability's own timeout is a failure.
                currentCoroutineContext().ensureActive()
                failed(id)
            } catch (e: Exception) {
                failed(id)
            }
            environment.record {
                TelemetryEvent.CapabilityCompleted(
                    it, context.correlationId, id, context.attempt, it - started,
                    result is CapabilityResult.Success, descriptor.sideEffect,
                )
            }
            result
        }
    }

    /** Result validation: the output must be encodable by the declared serializer. */
    private fun checked(capability: Capability<Any?, Any?>, result: CapabilityResult<Any?>): CapabilityResult<Any?> {
        if (result is CapabilityResult.Success) {
            try {
                ADARProtocol.json.encodeToJsonElement(capability.descriptor.key.output, result.value)
            } catch (e: Exception) {
                return invalid(capability.descriptor.id, "output does not match its schema")
            }
        }
        return result
    }

    private fun deny(correlationId: String, error: ADARError.UnauthorizedOperation): CapabilityResult.Failure {
        environment.record {
            TelemetryEvent.AuthorizationDecided(it, correlationId, error.subject, CommandOrigin.REDUCER.name, false, error.reason)
        }
        return CapabilityResult.Failure(error)
    }

    private fun invalid(capabilityId: String, detail: String) =
        CapabilityResult.Failure(ADARError.SchemaValidationFailed(capabilityId, detail))

    private fun failed(capabilityId: String) =
        CapabilityResult.Failure(ADARError.CapabilityExecutionFailed(capabilityId, "exception", retryable = false))
}
