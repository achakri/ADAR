@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, io.github.achakri.adar.contracts.InternalADARApi::class)

package io.github.achakri.adar.runtime.internal

import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CommandOrigin
import io.github.achakri.adar.capabilities.StreamCapability
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.AuthRequirement
import io.github.achakri.adar.contracts.CancellationScope
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.StreamActivity
import io.github.achakri.adar.contracts.StreamCommand
import io.github.achakri.adar.contracts.StreamUpdate
import io.github.achakri.adar.observability.StreamStopReason
import io.github.achakri.adar.observability.TelemetryEvent
import io.github.achakri.adar.security.PolicyDecision
import io.github.achakri.adar.security.PolicyEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The registered streams and the runtime-wide limit on how many are collected at once. */
internal class StreamCatalog(
    streams: List<StreamCapability<*, *>>,
    private val maxActive: Int,
) {
    private val byId = streams.associateBy { it.descriptor.id }
    private val active = MutableStateFlow(0)

    @Suppress("UNCHECKED_CAST")
    fun stream(id: String): StreamCapability<Any?, Any?>? = byId[id] as StreamCapability<Any?, Any?>?

    fun tryAcquire(): Boolean {
        while (true) {
            val count = active.value
            if (count >= maxActive) return false
            if (active.compareAndSet(count, count + 1)) return true
        }
    }

    fun release() = active.update { it - 1 }
}

/** What a producer has left for the lane: at most the latest value, then how it ended. */
private data class Slot(
    val value: CapabilityResult.Success<Any?>? = null,
    val end: StreamUpdate<Nothing>? = null,
    val skipped: Int = 0,
) {
    val isEmpty: Boolean get() = value == null && end == null
}

/** One key's stream on one screen. Changed only by the screen's lane. */
private class Subscription(
    val command: StreamCommand.Observe,
    val correlationId: String,
    val stream: StreamCapability<Any?, Any?>,
    val input: Any?,
    var epoch: Long,
) {
    var job: Job? = null
    var expiry: Job? = null

    /** Changes on every open, so a message from an earlier collection is ignored. */
    var generation = 0L
    var slot = MutableStateFlow(Slot())
    var delivered = 0
    var skipped = 0
}

/** How a stream reaches the screen that observes it. */
internal fun interface StreamSink {
    fun deliver(streamId: String, correlationId: String, origin: CommandOrigin, update: StreamUpdate<Any?>)
}

/**
 * The streams of one screen instance. Everything runs on the screen's lane except the collecting
 * coroutines, which only write their slot, and [dispose].
 */
internal class ScreenStreams(
    private val catalog: StreamCatalog,
    private val policy: PolicyEngine,
    private val environment: Environment,
    private val scope: CoroutineScope,
    private val owner: String?,
    private val background: () -> Boolean,
    /** Wakes the lane; it then calls [drain], [reconsider] or [refused]. */
    private val post: (LaneMessage) -> Unit,
    private val sink: StreamSink,
) {
    /** A flow only so that [dispose], called from another thread, can take them all. */
    private val live = MutableStateFlow<Map<String, Subscription>>(emptyMap())
    private var visible = false

    fun apply(command: StreamCommand, correlationId: String, origin: CommandOrigin) {
        when (command) {
            is StreamCommand.Stop -> live.value[command.key]?.let {
                // Nor may a model turn off something the application started.
                if (origin == CommandOrigin.AGENT) {
                    environment.record { now ->
                        TelemetryEvent.AuthorizationDecided(
                            now, correlationId, it.command.streamId, origin.name, false, DenialReason.AGENT_NOT_ALLOWED,
                        )
                    }
                } else {
                    release(it, StreamStopReason.STOPPED)
                }
            }
            is StreamCommand.Observe -> observe(command, correlationId, origin)
        }
    }

    private fun observe(command: StreamCommand.Observe, correlationId: String, origin: CommandOrigin) {
        val previous = live.value[command.key]
        if (previous != null && previous.command == command) return
        val id = command.streamId
        fun refuse(error: ADARError) {
            // A model must not be able to disturb a stream the application started.
            if (previous != null && origin != CommandOrigin.AGENT) release(previous, StreamStopReason.REPLACED)
            if (error is ADARError.UnauthorizedOperation) {
                environment.record {
                    TelemetryEvent.AuthorizationDecided(it, correlationId, id, origin.name, false, error.reason)
                }
            } else {
                environment.record { TelemetryEvent.ExecutionFailed(it, correlationId, error) }
            }
            post(LaneMessage.StreamRefused(id, correlationId, origin, error))
        }
        fun deny(reason: DenialReason) = refuse(ADARError.UnauthorizedOperation(id, reason))
        fun invalid(detail: String) = refuse(ADARError.SchemaValidationFailed(id, detail))

        val stream = catalog.stream(id) ?: return deny(DenialReason.UNKNOWN_CAPABILITY)
        if (origin == CommandOrigin.AGENT) return deny(DenialReason.AGENT_NOT_ALLOWED)
        val session = environment.session()
        if (owner != null && owner != (session as? ADARSession.Authenticated)?.subjectRef) {
            return deny(DenialReason.SESSION_INVALID)
        }
        denial(stream, session)?.let { return refuse(it) }

        val descriptor = stream.descriptor
        val payload = if (command.inputVersion == descriptor.key.version) {
            command.input
        } else {
            descriptor.inputMigration?.upgraded(command.inputVersion, descriptor.key.version, command.input)
                ?: return invalid("input version mismatch")
        }
        val input = try {
            ADARProtocol.json.decodeFromJsonElement(descriptor.key.input, payload)
        } catch (e: IllegalArgumentException) { // includes SerializationException
            return invalid("input does not decode")
        }
        val violations = try {
            stream.validate(input)
        } catch (e: Exception) {
            return refuse(ADARError.CapabilityExecutionFailed(id, "exception", retryable = false))
        }
        if (violations.isNotEmpty()) return invalid(violations.joinToString())

        previous?.let { release(it, StreamStopReason.REPLACED) }
        val subscription = Subscription(command, correlationId, stream, input, session.epoch)
        live.update { it + (command.key to subscription) }
        environment.record {
            TelemetryEvent.AuthorizationDecided(it, correlationId, id, origin.name, true, null)
        }
        environment.record { TelemetryEvent.StreamStarted(it, correlationId, id) }
        armExpiry(subscription, session)
        if (shouldRun(subscription)) open(subscription)
    }

    /** Null when the current session may read this stream. */
    private fun denial(stream: StreamCapability<Any?, Any?>, session: ADARSession): ADARError? {
        val decision = policy.authorize(stream.descriptor, CommandOrigin.REDUCER, session, session.epoch, session.epoch)
        return (decision as? PolicyDecision.Deny)?.error
    }

    fun setVisible(value: Boolean) {
        visible = value
    }

    private fun shouldRun(subscription: Subscription): Boolean =
        subscription.command.activeWhen == StreamActivity.WHILE_ALIVE || (visible && !background())

    /** Pauses and resumes after the screen or the application moved. */
    fun reconcile() {
        live.value.values.toList().forEach { subscription ->
            val running = subscription.job != null
            when {
                shouldRun(subscription) && !running -> if (permitted(subscription)) open(subscription)
                !shouldRun(subscription) && running -> pause(subscription)
            }
        }
    }

    /** The session changed or expired. */
    fun reauthorize() {
        live.value.values.toList().forEach { subscription ->
            val session = environment.session()
            val error = denial(subscription.stream, session)
            audit(subscription, error)
            if (error != null) {
                end(subscription, StreamStopReason.SESSION, error)
            } else {
                subscription.epoch = session.epoch
                armExpiry(subscription, session)
            }
        }
    }

    /** Checked before anything is opened or delivered; ends the stream when it fails. */
    private fun permitted(subscription: Subscription): Boolean {
        val session = environment.session()
        val authenticated = session as? ADARSession.Authenticated
        // The whole policy every time: recent authentication lapses without the session changing.
        val error = if (owner != null && owner != authenticated?.subjectRef) {
            ADARError.UnauthorizedOperation(subscription.command.streamId, DenialReason.SESSION_INVALID)
        } else {
            denial(subscription.stream, session)
        }
        if (error != null) {
            audit(subscription, error)
            end(subscription, StreamStopReason.SESSION, error)
            return false
        }
        subscription.epoch = session.epoch
        return true
    }

    private fun audit(subscription: Subscription, error: ADARError?) {
        environment.record {
            TelemetryEvent.AuthorizationDecided(
                it, subscription.correlationId, subscription.command.streamId, CommandOrigin.REDUCER.name,
                error == null, (error as? ADARError.UnauthorizedOperation)?.reason,
            )
        }
    }

    private fun armExpiry(subscription: Subscription, session: ADARSession) {
        subscription.expiry?.cancel()
        val authenticated = session as? ADARSession.Authenticated ?: return
        val access = subscription.stream.descriptor.access
        // The first millisecond at which a recent sign-in no longer counts.
        val stale = (authenticated.authenticatedAtMillis + access.recentAuthMaxAgeMillis + 1)
            .takeIf { access.authentication == AuthRequirement.RECENTLY_AUTHENTICATED }
        val expiresAt = listOfNotNull(authenticated.expiresAtMillis, stale).minOrNull() ?: return
        // At least a millisecond: an expired session is refused, so this cannot spin.
        val wait = (expiresAt - environment.clock.nowMillis()).coerceAtLeast(1)
        subscription.expiry = scope.launch {
            delay(wait)
            post(LaneMessage.StreamsReauthorize)
        }
    }

    private fun open(subscription: Subscription) {
        val id = subscription.command.streamId
        if (!catalog.tryAcquire()) {
            end(subscription, StreamStopReason.LIMIT, ADARError.CapabilityExecutionFailed(id, "stream_limit", true))
            return
        }
        val generation = ++subscription.generation
        val slot = MutableStateFlow(Slot())
        subscription.slot = slot
        val key = subscription.command.key
        fun offer(change: (Slot) -> Slot) {
            if (slot.getAndUpdate(change).isEmpty) post(LaneMessage.StreamReady(key, generation))
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val end = collect(subscription) { value ->
                offer { it.copy(value = value, skipped = it.skipped + if (it.value != null) 1 else 0) }
            }
            offer { it.copy(end = end) }
        }
        subscription.job = job
        job.invokeOnCompletion { catalog.release() }
        job.start()
    }

    /** Runs on a producer coroutine until the source ends, retrying as its descriptor allows. */
    private suspend fun collect(
        subscription: Subscription,
        offerValue: (CapabilityResult.Success<Any?>) -> Unit,
    ): StreamUpdate<Nothing> {
        val descriptor = subscription.stream.descriptor
        val id = descriptor.id
        val retry = descriptor.retry
        var wait = retry.initialDelay
        var attempt = 1
        while (true) {
            var failure: ADARError? = null
            var produced = false
            try {
                coroutineScope {
                    val first = CompletableDeferred<Unit>()
                    val collecting = launch {
                        val context = CapabilityContext(
                            subscription.correlationId, null, CommandOrigin.REDUCER, subscription.epoch, attempt,
                        )
                        subscription.stream.open(subscription.input, context)
                            // Nothing after the first failure is read.
                            .transformWhile { result ->
                                this.emit(result)
                                result is CapabilityResult.Success
                            }
                            .collect { result ->
                                first.complete(Unit)
                                when (result) {
                                    is CapabilityResult.Success -> {
                                        produced = true
                                        offerValue(result)
                                    }
                                    is CapabilityResult.Failure -> failure = result.error
                                }
                            }
                        first.complete(Unit)
                    }
                    // The timeout bounds the wait for the first answer only.
                    if (withTimeoutOrNull(descriptor.timeout) { first.await() } == null) {
                        collecting.cancel()
                        failure = ADARError.ExecutionTimeout(
                            id, descriptor.timeout.inWholeMilliseconds, outcomeUnknown = false,
                        )
                    }
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                failure = ADARError.CapabilityExecutionFailed(id, "exception", retryable = false)
            } catch (e: Exception) {
                failure = ADARError.CapabilityExecutionFailed(id, "exception", retryable = false)
            }
            val error = failure ?: return StreamUpdate.Completed
            if (produced) {
                attempt = 1
                wait = retry.initialDelay
            }
            if (!error.retryable || attempt >= retry.maxAttempts) return StreamUpdate.Failed(error)
            delay(wait)
            wait *= retry.multiplier
            attempt++
        }
    }

    /** Hands over what a producer left. */
    fun drain(key: String, generation: Long) {
        val subscription = live.value[key]?.takeIf { it.generation == generation && it.job != null } ?: return
        if (!permitted(subscription)) return
        val slot = subscription.slot.getAndUpdate { Slot() }
        subscription.skipped += slot.skipped
        val id = subscription.command.streamId
        slot.value?.let { success ->
            try {
                ADARProtocol.json.encodeToJsonElement(subscription.stream.descriptor.key.output, success.value)
            } catch (e: Exception) {
                val error = ADARError.SchemaValidationFailed(id, "output does not match its schema")
                environment.record { TelemetryEvent.ExecutionFailed(it, subscription.correlationId, error) }
                return end(subscription, StreamStopReason.FAILED, error)
            }
            subscription.delivered++
            sink.deliver(id, subscription.correlationId, CommandOrigin.REDUCER, StreamUpdate.Value(success.value))
        }
        val end = slot.end ?: return
        // Delivering the value may have stopped or replaced this stream.
        if (live.value[key] !== subscription) return
        val reason = if (end is StreamUpdate.Failed) StreamStopReason.FAILED else StreamStopReason.COMPLETED
        // Released first, so the screen's answer may observe the same key again.
        release(subscription, reason)
        sink.deliver(id, subscription.correlationId, CommandOrigin.REDUCER, end)
    }

    fun refused(message: LaneMessage.StreamRefused) {
        sink.deliver(message.streamId, message.correlationId, message.origin, StreamUpdate.Failed(message.error))
    }

    fun cancel(correlationId: String) {
        live.value.values.filter { it.correlationId == correlationId }.forEach {
            end(it, StreamStopReason.STOPPED, ADARError.OperationCancelled(correlationId, CancellationScope.UI))
        }
    }

    private fun end(subscription: Subscription, reason: StreamStopReason, error: ADARError) {
        release(subscription, reason)
        val id = subscription.command.streamId
        sink.deliver(id, subscription.correlationId, CommandOrigin.REDUCER, StreamUpdate.Failed(error))
    }

    private fun pause(subscription: Subscription) {
        subscription.job?.cancel()
        subscription.job = null
        subscription.generation++
    }

    private fun release(subscription: Subscription, reason: StreamStopReason) {
        val key = subscription.command.key
        val before = live.getAndUpdate { if (it[key] === subscription) it - key else it }
        if (before[key] !== subscription) return
        stopped(subscription, reason)
    }

    private fun stopped(subscription: Subscription, reason: StreamStopReason) {
        pause(subscription)
        subscription.expiry?.cancel()
        environment.record {
            TelemetryEvent.StreamStopped(
                it, subscription.correlationId, subscription.command.streamId, reason,
                subscription.delivered, subscription.skipped,
            )
        }
    }

    /** Nothing is delivered. */
    fun dispose() {
        live.getAndUpdate { emptyMap() }.values.forEach { stopped(it, StreamStopReason.DISPOSED) }
    }
}
