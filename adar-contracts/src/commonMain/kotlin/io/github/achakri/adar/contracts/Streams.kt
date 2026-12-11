package io.github.achakri.adar.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** When a stream is collected. [WHILE_VISIBLE] pauses behind other screens and in the background. */
@Serializable
public enum class StreamActivity { WHILE_VISIBLE, WHILE_ALIVE }

/**
 * Pure data a reducer returns to start or stop a live source. Not an [ADARCommand], so no model
 * proposal can express one.
 */
@Serializable
public sealed interface StreamCommand {
    /** Does nothing if [key] already observes the same input; replaces it if the input differs. */
    @Serializable @SerialName("observe")
    public data class Observe(
        val streamId: String,
        val input: JsonElement,
        val inputVersion: Int,
        val key: String,
        val activeWhen: StreamActivity = StreamActivity.WHILE_VISIBLE,
    ) : StreamCommand

    @Serializable @SerialName("stop")
    public data class Stop(val key: String) : StreamCommand
}

/** Starts observing the stream registered under this key. */
public fun <I, O> CapabilityKey<I, O>.observe(
    input: I,
    key: String = id,
    activeWhen: StreamActivity = StreamActivity.WHILE_VISIBLE,
): StreamCommand.Observe =
    StreamCommand.Observe(id, ADARProtocol.json.encodeToJsonElement(this.input, input), version, key, activeWhen)

/** What a screen learns from a stream. [Failed] and [Completed] end it and release its key. */
public sealed interface StreamUpdate<out O> {
    public data class Value<O>(val value: O) : StreamUpdate<O>

    public data class Failed(val error: ADARError) : StreamUpdate<Nothing>

    public data object Completed : StreamUpdate<Nothing>
}
