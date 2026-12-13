package io.github.achakri.adar.runtime.internal

import io.github.achakri.adar.contracts.ADARAppEffect
import io.github.achakri.adar.capabilities.CommandOrigin
import io.github.achakri.adar.contracts.ADARBuiltInEffect
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.CancellationScope
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.OperationPhase
import io.github.achakri.adar.contracts.OperationStatus
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.observability.TelemetryEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

private enum class Stage { PENDING, EXECUTING, CANCELLED }

private class Operation(
    val id: Long,
    val request: CommandRequest,
    val sideEffect: SideEffect,
    val originInstanceId: String,
    val subject: String?,
) {
    val stage = MutableStateFlow(Stage.PENDING)
    val awaitingConfirmation = MutableStateFlow(false)
    var job: Job? = null
}

internal data class TrackedOperation(
    val id: Long,
    val originInstanceId: String,
    val subject: String?,
    val status: OperationStatus,
)

/** Where an operation's screen can be reached, if it still exists. */
internal interface OperationOrigin {
    fun isAlive(instanceId: String): Boolean
    fun deliver(instanceId: String, request: CommandRequest, result: CapabilityResult<Any?>)
    fun effect(instanceId: String, effect: ADARAppEffect)
}

/**
 * Owns side-effecting work. It runs in its own scope, so closing a screen never cancels a submitted
 * operation: only work that has not started executing can be cancelled.
 */
internal class OperationManager(
    private val scope: CoroutineScope,
    private val executor: ExecutionManager,
    private val environment: Environment,
    private val origin: OperationOrigin,
    private val retained: Int,
    private val publish: (List<OperationStatus>) -> Unit,
    /** Who is signed in now. */
    private val subject: () -> String?,
) {
    private val live = MutableStateFlow<Map<Long, Operation>>(emptyMap())
    private val tracked = MutableStateFlow<List<TrackedOperation>>(emptyList())
    private val nextId = MutableStateFlow(0L)

    fun submit(request: CommandRequest, sideEffect: SideEffect, originInstanceId: String) {
        val operation = Operation(nextId.getAndUpdate { it + 1 }, request, sideEffect, originInstanceId, subject())
        live.update { it + (operation.id to operation) }
        val control = object : ExecutionControl {
            override fun requestConfirmation(effect: ADARBuiltInEffect.ConfirmationRequired) {
                // Nobody could answer for a screen that is gone.
                if (!origin.isAlive(originInstanceId)) {
                    executor.resolveConfirmation(effect.confirmationId, false)
                    return
                }
                operation.awaitingConfirmation.value = true
                track(operation, OperationPhase.AWAITING_CONFIRMATION)
                origin.effect(originInstanceId, effect)
            }

            override fun tryStartExecuting(): Boolean {
                if (!operation.stage.compareAndSet(Stage.PENDING, Stage.EXECUTING)) return false
                operation.awaitingConfirmation.value = false
                track(operation, OperationPhase.RUNNING)
                return true
            }
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            finish(operation, executor.execute(request, control))
        }
        operation.job = job
        job.start()
    }

    private fun finish(operation: Operation, result: CapabilityResult<Any?>) {
        // Work refused before executing must still be claimed, or a concurrent cancel would answer too.
        operation.stage.compareAndSet(Stage.PENDING, Stage.EXECUTING)
        if (operation.stage.value == Stage.CANCELLED) return
        update(operation, operationPhaseOf(result))
        live.update { it - operation.id }
        deliver(operation, result)
    }

    /**
     * Cancels work that has not started executing. Running side effects are left alone. With [onlyModelProposed],
     * the application's own commands that share the correlation id (for example a delete the screen issued after
     * reading a model's result) are left for the user to answer.
     */
    fun cancel(correlationId: String, onlyModelProposed: Boolean = false) {
        live.value.values.filter {
            it.request.correlationId == correlationId &&
                (!onlyModelProposed || it.request.origin == CommandOrigin.AGENT)
        }.forEach { operation ->
            environment.record { TelemetryEvent.Cancelled(it, correlationId, CancellationScope.UI) }
            abandon(operation, ADARError.OperationCancelled(correlationId, CancellationScope.BUSINESS))
        }
    }

    fun onScreenDisposed(instanceId: String) {
        live.value.values
            .filter { it.originInstanceId == instanceId && it.awaitingConfirmation.value }
            .forEach {
                abandon(it, ADARError.OperationCancelled(it.request.correlationId, CancellationScope.BUSINESS))
            }
        refresh()
    }

    fun onSessionChanged(epoch: Long) {
        live.value.values.filter { it.request.epoch != epoch }.forEach {
            abandon(it, ADARError.UnauthorizedOperation(it.request.command.capabilityId, DenialReason.SESSION_INVALID))
        }
    }

    /** Forgets finished operations, for example after logout. */
    fun clearFinished() {
        val active = live.value.keys
        tracked.update { list -> list.filter { it.id in active } }
        refresh()
    }

    suspend fun drain(grace: Duration) {
        live.value.values.forEach {
            abandon(it, ADARError.OperationCancelled(it.request.correlationId, CancellationScope.BUSINESS))
        }
        withTimeoutOrNull(grace) { scope.coroutineContext.job.children.toList().joinAll() }
    }

    private fun abandon(operation: Operation, error: ADARError) {
        if (!operation.stage.compareAndSet(Stage.PENDING, Stage.CANCELLED)) return
        operation.job?.cancel()
        update(operation, OperationPhase.FAILED)
        live.update { it - operation.id }
        deliver(operation, CapabilityResult.Failure(error))
    }

    private fun deliver(operation: Operation, result: CapabilityResult<Any?>) {
        origin.deliver(operation.originInstanceId, operation.request, result)
    }

    private fun status(operation: Operation, phase: OperationPhase) = TrackedOperation(
        operation.id,
        operation.originInstanceId,
        operation.subject,
        OperationStatus(
            operation.request.correlationId, operation.request.command.capabilityId, operation.sideEffect, phase,
            detached = false,
        ),
    )

    private fun track(operation: Operation, phase: OperationPhase) {
        val entry = status(operation, phase)
        tracked.update { list ->
            val next = if (list.any { it.id == entry.id }) {
                list.map { if (it.id == entry.id) entry else it }
            } else {
                list + entry
            }
            // Keep every live operation plus the most recent finished ones.
            val overflow = next.size - retained
            if (overflow <= 0) {
                next
            } else {
                val drop = next.filter { it.id !in live.value }.take(overflow).map { it.id }.toSet()
                next.filter { it.id !in drop }
            }
        }
        refresh()
    }

    /** Updates an operation that was already visible; work denied before running is never listed. */
    private fun update(operation: Operation, phase: OperationPhase) {
        if (tracked.value.any { it.id == operation.id }) track(operation, phase)
    }

    fun refresh() {
        val current = subject()
        publish(
            tracked.value.filter { it.subject == null || it.subject == current }
                .map { it.status.copy(detached = !origin.isAlive(it.originInstanceId)) },
        )
    }
}
