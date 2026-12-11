package io.github.achakri.adar.runtime.internal

import io.github.achakri.adar.contracts.ADARClock
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.IdGenerator
import io.github.achakri.adar.contracts.withoutDetail
import io.github.achakri.adar.observability.ADARTelemetry
import io.github.achakri.adar.observability.TelemetryEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Cross-cutting services shared by the runtime's lanes. */
internal class Environment(
    val clock: ADARClock,
    val ids: IdGenerator,
    private val telemetry: ADARTelemetry,
    val session: () -> ADARSession,
    private val strict: Boolean,
    private val scope: () -> CoroutineScope,
) {
    /** A failing sink must never break a lane. */
    inline fun record(event: (nowMillis: Long) -> TelemetryEvent) {
        emit(event(clock.nowMillis()))
    }

    fun emit(event: TelemetryEvent) {
        val safe = when (event) {
            is TelemetryEvent.EventRejected -> event.copy(error = event.error.withoutDetail())
            is TelemetryEvent.ExecutionFailed -> event.copy(error = event.error.withoutDetail())
            is TelemetryEvent.FallbackUsed -> event.copy(error = event.error.withoutDetail())
            is TelemetryEvent.InteractionCompleted -> event.copy(
                result = event.result.copy(errors = event.result.errors.map { it.withoutDetail() }),
            )
            else -> event
        }
        try {
            telemetry.record(safe)
        } catch (_: Exception) {
        }
    }

    /** In strict mode a programming error escapes as an uncaught exception; the lane survives. */
    fun programmingError(message: String, cause: Throwable? = null) {
        if (strict) scope().launch { throw IllegalStateException(message, cause) }
    }
}
