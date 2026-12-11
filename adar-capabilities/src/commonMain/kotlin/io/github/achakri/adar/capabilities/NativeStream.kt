package io.github.achakri.adar.capabilities

import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.contracts.CapabilityResult
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow

/** How a native source reports. Safe to call from any thread; calls after the end are ignored. */
public interface NativeStreamSink {
    /** One complete value, as JSON of the stream's output type. */
    public fun next(outputJson: String)

    /** Ends the stream. [code] reaches telemetry, so use a short fixed word, never user data. */
    public fun failed(code: String, retryable: Boolean)

    /** Ends the stream normally. */
    public fun completed()
}

/** Stops a native source. Called once, possibly from another thread than the one that opened it. */
public fun interface NativeStreamHandle {
    public fun close()
}

/**
 * A live source written outside Kotlin, for example in Swift. [open] is called on a **background
 * thread**: a Swift implementation must not be bound to the main actor. It must not throw.
 */
public fun interface NativeStreamSource {
    public fun open(inputJson: String, sink: NativeStreamSink): NativeStreamHandle
}

/** Makes a [NativeStreamSource] a [StreamCapability]. Input and output cross the boundary as JSON. */
public class NativeStreamCapability<I, O>(
    override val descriptor: CapabilityDescriptor<I, O>,
    private val source: NativeStreamSource,
) : StreamCapability<I, O> {
    override fun open(input: I, context: CapabilityContext): Flow<CapabilityResult<O>> = callbackFlow {
        val sink = object : NativeStreamSink {
            override fun next(outputJson: String) {
                val value = try {
                    ADARProtocol.json.decodeFromString(descriptor.key.output, outputJson)
                } catch (e: IllegalArgumentException) { // includes SerializationException
                    // The text is left out: it is the source's data.
                    val error = ADARError.SchemaValidationFailed(descriptor.id, "output does not match its schema")
                    trySend(CapabilityResult.Failure(error))
                    close()
                    return
                }
                trySend(CapabilityResult.Success(value))
            }

            override fun failed(code: String, retryable: Boolean) {
                trySend(CapabilityResult.Failure(ADARError.CapabilityExecutionFailed(descriptor.id, code, retryable)))
                close()
            }

            override fun completed() {
                close()
            }
        }
        val handle = source.open(ADARProtocol.json.encodeToString(descriptor.key.input, input), sink)
        awaitClose { handle.close() }
        // Unbounded so that an end can never push out the value before it; the runtime keeps only the latest.
    }.buffer(Channel.UNLIMITED)
}
