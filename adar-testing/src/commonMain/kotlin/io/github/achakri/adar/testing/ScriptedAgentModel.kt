package io.github.achakri.adar.testing

import io.github.achakri.adar.contracts.ADARProtocol
import io.github.achakri.adar.inference.InferenceRequest
import io.github.achakri.adar.inference.InferenceResult
import io.github.achakri.adar.inference.MockInferenceProvider
import io.github.achakri.adar.inference.ProviderInfo
import io.github.achakri.adar.inference.ProviderKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One thing a scripted model asks for. */
public sealed interface ScriptedAction {
    public data class Invoke(val capabilityId: String, val arguments: JsonObject = JsonObject(emptyMap())) : ScriptedAction
    public data class Navigate(val destinationId: String, val params: JsonObject = JsonObject(emptyMap())) : ScriptedAction
    public data class Emit(val eventType: String, val payload: JsonObject) : ScriptedAction
}

/**
 * A model that answers from a script, for testing how an app behaves through a bounded loop (ADR-0024).
 * [answer] gets the step and the sanitized input the runtime built, and returns the actions for that step;
 * an empty list means "done". Give [provider] to `localProvider` or `cloudProvider`.
 */
public class ScriptedAgentModel(
    private val confidence: Double = 0.9,
    private val answer: (step: Int, input: JsonObject) -> List<ScriptedAction>,
) {
    public val provider: MockInferenceProvider = MockInferenceProvider(
        ProviderInfo("scripted", ProviderKind.MOCK, "1"),
    ) { request: InferenceRequest ->
        val step = (request.input["step"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 0
        InferenceResult.Success(proposal(answer(step, request.input)), provider.info, 1)
    }

    /** Everything the runtime sent this model, in order. */
    public val requests: List<InferenceRequest> get() = provider.requests

    private fun proposal(actions: List<ScriptedAction>): JsonObject = buildJsonObject {
        put("confidence", confidence)
        put(
            "actions",
            JsonArray(
                actions.map { action ->
                    when (action) {
                        is ScriptedAction.Invoke -> buildJsonObject {
                            put("type", "invoke"); put("capabilityId", action.capabilityId)
                            put("arguments", action.arguments)
                        }
                        is ScriptedAction.Navigate -> buildJsonObject {
                            put("type", "navigate"); put("destinationId", action.destinationId)
                            put("params", action.params)
                        }
                        is ScriptedAction.Emit -> buildJsonObject {
                            put("type", "emit"); put("eventType", action.eventType); put("payload", action.payload)
                        }
                    }
                },
            ),
        )
    }

    public companion object {
        /** Answers step 0 with the first list, step 1 with the second, and so on; then "done". */
        public fun steps(vararg actions: List<ScriptedAction>, confidence: Double = 0.9): ScriptedAgentModel =
            ScriptedAgentModel(confidence) { step, _ -> actions.getOrNull(step) ?: emptyList() }
    }
}

/**
 * Fails if [canary] reached the model in any request, in its input or its instructions. The message names the
 * request, not the canary, so a failing test does not print the secret it was looking for.
 */
public fun MockInferenceProvider.assertNeverSentToModel(canary: String) {
    requests.forEachIndexed { index, request ->
        val seen = canary in request.input.toString() || canary in request.instructions
        if (seen) throw AssertionError("a protected value was sent to the model in request $index (step ${request.requestId.substringAfterLast(':')})")
    }
}

public fun ScriptedAgentModel.assertNeverSentToModel(canary: String): Unit = provider.assertNeverSentToModel(canary)

/** Fails if [canary] is anywhere in a recording, which is what would be stored or shared. */
public fun List<io.github.achakri.adar.observability.RecordedEntry>.assertNeverRecorded(canary: String) {
    if (canary in ADARProtocol.json.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(io.github.achakri.adar.observability.RecordedEntry.serializer()),
            this,
        )
    ) {
        throw AssertionError("a protected value is in the recording")
    }
}
