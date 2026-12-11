package io.github.achakri.adar.inference

import io.github.achakri.adar.contracts.ADARError
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration

/** Where a provider's model runs. */
public enum class ProviderKind { LOCAL, CLOUD, MOCK }

/** Identity of an inference provider, used in diagnostics. */
public data class ProviderInfo(val id: String, val kind: ProviderKind, val modelVersion: String?)

/** What a model is asked to do. */
public enum class InferenceTask { CLASSIFY_INTENT, EXTRACT, PLAN }

/** One model call: trusted instructions, sanitized input and the required output shape. */
public data class InferenceRequest(
    val requestId: String,
    val task: InferenceTask,
    val templateId: String,
    val templateVersion: Int,
    /** Fixed, trusted template text. */
    val instructions: String,
    /** Sanitized context; untrusted parts are delimited. */
    val input: JsonObject,
    val outputSchema: JsonObject,
    val maxOutputTokens: Int = 512,
    val timeout: Duration,
)

/** A model's raw answer, still untrusted, or a failure. */
public sealed interface InferenceResult {
    public data class Success(val output: JsonElement, val info: ProviderInfo, val latencyMillis: Long) : InferenceResult
    public data class Failure(val error: ADARError, val info: ProviderInfo) : InferenceResult
}

/** Access to a model. Implementations return failures rather than throwing. */
public interface InferenceProvider {
    public val info: ProviderInfo

    public suspend fun isAvailable(): Boolean

    public suspend fun generate(request: InferenceRequest): InferenceResult
}

/** A model on the device. */
public interface LocalInferenceProvider : InferenceProvider

/** Must call the application's own backend; vendor keys never ship in the app. */
public interface CloudInferenceProvider : InferenceProvider

/** Tries each available provider in order; the first success wins. */
public class FallbackInferenceProvider(private val providers: List<InferenceProvider>) : InferenceProvider {
    init {
        require(providers.isNotEmpty()) { "At least one provider is required" }
    }

    override val info: ProviderInfo = ProviderInfo("fallback", providers.first().info.kind, null)

    override suspend fun isAvailable(): Boolean = providers.any { it.isAvailable() }

    override suspend fun generate(request: InferenceRequest): InferenceResult {
        var failure: InferenceResult = InferenceResult.Failure(
            ADARError.InferenceUnavailable(info.id, "no provider is available"),
            info,
        )
        for (provider in providers) {
            if (!provider.isAvailable()) continue
            val result = provider.generate(request)
            if (result is InferenceResult.Success) return result
            failure = result
        }
        return failure
    }
}

/** Scripted provider for tests and samples. */
public class MockInferenceProvider(
    override val info: ProviderInfo = ProviderInfo("mock", ProviderKind.MOCK, "mock-1"),
    private val respond: suspend (InferenceRequest) -> InferenceResult,
) : LocalInferenceProvider, CloudInferenceProvider {
    private val recorded = mutableListOf<InferenceRequest>()
    public val requests: List<InferenceRequest> get() = recorded

    override suspend fun isAvailable(): Boolean = true

    override suspend fun generate(request: InferenceRequest): InferenceResult {
        recorded += request
        return respond(request)
    }
}
