package io.github.achakri.adar.observability

import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.StrategyKind
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * One line of a session recording. The runtime removes data above the recorder's classification
 * before handing an entry over, and never records secrets.
 */
@Serializable
public sealed interface RecordedEntry {
    @Serializable @SerialName("header")
    public data class Header(val protocol: Int, val applicationId: String) : RecordedEntry

    @Serializable @SerialName("screen")
    public data class Screen(val instanceId: String, val screenId: String) : RecordedEntry

    @Serializable @SerialName("input")
    public data class Input(val envelope: ADAREventEnvelope) : RecordedEntry

    /** Navigation asked for by the host, such as the back button. */
    @Serializable @SerialName("navigation")
    public data class Navigation(val request: NavigationRequest) : RecordedEntry

    @Serializable @SerialName("result")
    public data class Result(
        val correlationId: String,
        val capabilityId: String,
        val value: JsonElement?,
        val error: ADARError?,
    ) : RecordedEntry

    /** One delivery from a stream. [end] marks the last; with an [error] it failed. */
    @Serializable @SerialName("stream")
    public data class StreamValue(
        val correlationId: String,
        val streamId: String,
        val value: JsonElement?,
        val error: ADARError?,
        val end: Boolean,
    ) : RecordedEntry

    @Serializable @SerialName("decision")
    public data class Decision(
        val correlationId: String,
        val strategy: StrategyKind,
        /** Null when the strategy failed. */
        val commands: List<ADARCommand>?,
    ) : RecordedEntry

    /** How a model-driven interaction ended (ADR-0024). [reason] is a `LoopEndReason` name. */
    @Serializable @SerialName("loopEnded")
    public data class LoopEnded(val correlationId: String, val reason: String, val steps: Int) : RecordedEntry

    @Serializable @SerialName("confirmation")
    public data class Confirmation(val approved: Boolean, val allowForSession: Boolean = false) : RecordedEntry

    /** A hash, so state values are not stored. */
    @Serializable @SerialName("commit")
    public data class Commit(val instanceId: String, val revision: Long, val stateHash: String) : RecordedEntry
}

/** Called from several threads; must be thread-safe, quick and must not throw. */
public fun interface EventRecorder {
    public fun record(entry: RecordedEntry)
}

/** One JSON object per line. */
public fun List<RecordedEntry>.toJsonLines(): String =
    joinToString("\n") { ADARProtocol.json.encodeToString(RecordedEntry.serializer(), it) }

public fun parseRecording(jsonLines: String): List<RecordedEntry> =
    jsonLines.lineSequence().filter { it.isNotBlank() }
        .map { ADARProtocol.json.decodeFromString(RecordedEntry.serializer(), it) }
        .toList()
