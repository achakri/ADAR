package io.github.achakri.adar.sample

import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.inference.CloudInferenceProvider
import io.github.achakri.adar.inference.InferenceRequest
import io.github.achakri.adar.inference.InferenceResult
import io.github.achakri.adar.inference.ProviderInfo
import io.github.achakri.adar.inference.ProviderKind
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.TimeSource

data class BackendResponse(val status: Int, val body: String)

/**
 * One POST to the application's own backend, which holds the model vendor's key. A real transport
 * adds the user's session credential here, outside the prompt. Throws when the backend is unreachable.
 */
fun interface BackendTransport {
    suspend fun post(body: String, headers: Map<String, String>): BackendResponse
}

class BackendInferenceProvider(private val transport: BackendTransport) : CloudInferenceProvider {
    override val info = ProviderInfo("backend-proxy", ProviderKind.CLOUD, null)

    override suspend fun isAvailable(): Boolean = true

    override suspend fun generate(request: InferenceRequest): InferenceResult {
        val started = TimeSource.Monotonic.markNow()
        val body = buildJsonObject {
            put("requestId", request.requestId)
            put("task", request.task.name)
            put("templateId", request.templateId)
            put("templateVersion", request.templateVersion)
            put("instructions", request.instructions)
            put("input", request.input)
            put("outputSchema", request.outputSchema)
            put("maxOutputTokens", request.maxOutputTokens)
        }.toString()
        val response = try {
            transport.post(body, mapOf("Content-Type" to "application/json"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return InferenceResult.Failure(ADARError.NetworkUnavailable(), info)
        }
        if (response.status != 200) {
            return InferenceResult.Failure(ADARError.InferenceUnavailable(info.id, "http ${response.status}"), info)
        }
        // The parser accepts bare words, so require an object.
        val output = try {
            ADARProtocol.json.parseToJsonElement(response.body) as? JsonObject
        } catch (e: IllegalArgumentException) { // includes SerializationException
            null
        } ?: return InferenceResult.Failure(
            ADARError.InvalidModelOutput(info.id, listOf("body is not a JSON object")),
            info,
        )
        return InferenceResult.Success(output, info, started.elapsedNow().inWholeMilliseconds)
    }
}

/** A plain HTTP client for the sample. A real application uses its own, with TLS and the session credential. */
expect fun httpTransport(url: String): BackendTransport
