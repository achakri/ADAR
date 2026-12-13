package io.github.achakri.adar.observability

import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARExecutionResult
import io.github.achakri.adar.contracts.CancellationScope
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.EventSource
import io.github.achakri.adar.contracts.SideEffect
import io.github.achakri.adar.contracts.StrategyKind
import io.github.achakri.adar.contracts.UpdateSource

/** How much telemetry the application receives. */
public enum class DiagnosticLevel { OFF, ERRORS, STANDARD, VERBOSE }

/** Called from several threads at once, so implementations must be thread-safe. */
public fun interface ADARTelemetry {
    public fun record(event: TelemetryEvent)

    public companion object {
        public val None: ADARTelemetry = ADARTelemetry { }
    }
}

/** Why a stream was closed. Pausing does not close one. */
public enum class StreamStopReason { STOPPED, REPLACED, DISPOSED, FAILED, COMPLETED, SESSION, LIMIT }

/** Structurally unable to carry payloads, state values, prompts or user text. */
public sealed interface TelemetryEvent {
    public val timestampMillis: Long
    public val correlationId: String?
    public val level: DiagnosticLevel

    public data class EventAccepted(
        override val timestampMillis: Long, override val correlationId: String?,
        val eventId: String, val eventType: String, val source: EventSource, val route: String?,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.VERBOSE
    }

    public data class EventRejected(
        override val timestampMillis: Long, override val correlationId: String?,
        val eventId: String, val eventType: String, val error: ADARError,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.ERRORS
    }

    public data class StateCommitted(
        override val timestampMillis: Long, override val correlationId: String?,
        val instanceId: String, val screenId: String, val revision: Long, val source: UpdateSource, val reduceNanos: Long,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.VERBOSE
    }

    public data class StrategySelected(
        override val timestampMillis: Long, override val correlationId: String?,
        val eventType: String, val chain: List<StrategyKind>,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.STANDARD
    }

    public data class InferenceCompleted(
        override val timestampMillis: Long, override val correlationId: String?,
        val providerId: String, val modelVersion: String?, val latencyMillis: Long, val success: Boolean,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.STANDARD
    }

    public data class AuthorizationDecided(
        override val timestampMillis: Long, override val correlationId: String?,
        val subject: String, val origin: String, val allowed: Boolean, val reason: DenialReason?,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = if (allowed) DiagnosticLevel.STANDARD else DiagnosticLevel.ERRORS
    }

    public data class CapabilityCompleted(
        override val timestampMillis: Long, override val correlationId: String?,
        val capabilityId: String, val attempt: Int, val latencyMillis: Long, val success: Boolean, val sideEffect: SideEffect,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.STANDARD
    }

    public data class StreamStarted(
        override val timestampMillis: Long, override val correlationId: String?, val streamId: String,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.STANDARD
    }

    public data class StreamStopped(
        override val timestampMillis: Long, override val correlationId: String?, val streamId: String,
        val reason: StreamStopReason, val delivered: Int, val skipped: Int,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.STANDARD
    }

    public data class NavigationDecided(
        override val timestampMillis: Long, override val correlationId: String?,
        val request: String, val destinationId: String?, val accepted: Boolean, val reason: DenialReason?,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.STANDARD
    }

    public data class ExecutionFailed(
        override val timestampMillis: Long, override val correlationId: String?, val error: ADARError,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.ERRORS
    }

    public data class Cancelled(
        override val timestampMillis: Long, override val correlationId: String?, val scope: CancellationScope,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.STANDARD
    }

    public data class FallbackUsed(
        override val timestampMillis: Long, override val correlationId: String?,
        val from: StrategyKind?, val to: StrategyKind?, val error: ADARError,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.ERRORS
    }

    /** A model-driven interaction ended. [reason] is the name of a fixed list; it holds no text from a model. */
    public data class AgentLoopEnded(
        override val timestampMillis: Long, override val correlationId: String?,
        val reason: String, val steps: Int, val mutations: Int,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.STANDARD
    }

    public data class InteractionCompleted(
        override val timestampMillis: Long, override val correlationId: String?, val result: ADARExecutionResult,
    ) : TelemetryEvent {
        override val level: DiagnosticLevel get() = DiagnosticLevel.STANDARD
    }
}

/** Forwards only the events at or below [level]. */
public fun ADARTelemetry.filtered(level: DiagnosticLevel): ADARTelemetry {
    val sink = this
    return ADARTelemetry { event -> if (event.level <= level) sink.record(event) }
}
