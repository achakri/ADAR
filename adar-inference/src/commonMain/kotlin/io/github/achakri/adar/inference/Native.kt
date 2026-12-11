package io.github.achakri.adar.inference

import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARProtocol
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.resume
import kotlin.time.TimeSource

/** Callback bridge for engines written in Swift or against an Android SDK. */
public interface NativeInferenceEngine {
    public val info: ProviderInfo

    public fun isAvailable(): Boolean

    public fun generate(requestJson: String, callback: NativeInferenceCallback): NativeCancellable
}

/** How a native engine reports its answer. Call one method, once. */
public interface NativeInferenceCallback {
    public fun onSuccess(outputJson: String)

    public fun onError(code: String, message: String)
}

/** Stops a native generation. */
public fun interface NativeCancellable {
    public fun cancel()
}

/** Adapts a [NativeInferenceEngine] to a coroutine-based provider. */
public class NativeLocalInferenceProvider(private val engine: NativeInferenceEngine) : LocalInferenceProvider {
    override val info: ProviderInfo get() = engine.info

    override suspend fun isAvailable(): Boolean = engine.isAvailable()

    override suspend fun generate(request: InferenceRequest): InferenceResult {
        val started = TimeSource.Monotonic.markNow()
        val payload = buildJsonObject {
            put("requestId", request.requestId)
            put("task", request.task.name)
            put("instructions", request.instructions)
            put("input", request.input)
            put("outputSchema", request.outputSchema)
            put("maxOutputTokens", request.maxOutputTokens)
        }.toString()
        return withTimeoutOrNull(request.timeout) {
            suspendCancellableCoroutine<InferenceResult> { continuation ->
                val call = engine.generate(
                    payload,
                    object : NativeInferenceCallback {
                        override fun onSuccess(outputJson: String) {
                            // The parser accepts bare words, so require an object.
                            val output = try {
                                ADARProtocol.json.parseToJsonElement(outputJson) as? JsonObject
                            } catch (e: IllegalArgumentException) {
                                null
                            }
                            val result = if (output == null) {
                                failure(ADARError.InvalidModelOutput(info.id, listOf("output is not a JSON object")))
                            } else {
                                InferenceResult.Success(output, info, started.elapsedNow().inWholeMilliseconds)
                            }
                            if (continuation.isActive) continuation.resume(result)
                        }

                        override fun onError(code: String, message: String) {
                            // The engine's message may quote the prompt, so only the code is kept.
                            if (continuation.isActive) {
                                continuation.resume(failure(ADARError.InferenceUnavailable(info.id, code)))
                            }
                        }
                    },
                )
                continuation.invokeOnCancellation { call.cancel() }
            }
        } ?: failure(ADARError.ExecutionTimeout(info.id, request.timeout.inWholeMilliseconds, outcomeUnknown = false))
    }

    private fun failure(error: ADARError) = InferenceResult.Failure(error, info)
}
