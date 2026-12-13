package io.github.achakri.adar.context

import io.github.achakri.adar.contracts.InternalADARApi
import io.github.achakri.adar.contracts.sha256Hex
import io.github.achakri.adar.contracts.ADARContext
import io.github.achakri.adar.contracts.CloudPolicy
import io.github.achakri.adar.contracts.DataClassification
import io.github.achakri.adar.contracts.InteractionContext
import io.github.achakri.adar.contracts.redact
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where context is going; it decides what may be included. */
public enum class InferenceTarget { LOCAL, CLOUD }

/** Size limits of what a model is given. */
public data class ContextBudget(
    val maxChars: Int = 6_000,
    val maxPriorSteps: Int = 3,
    val maxStringLength: Int = 500,
    /** In a bounded loop: one result's projection, and all of them together. Larger ones are left out. */
    val maxResultChars: Int = 1_200,
    val maxResultsChars: Int = 3_000,
    /** The same caps for the device's own model, whose context is far smaller. */
    val maxLocalResultChars: Int = 400,
    val maxLocalResultsChars: Int = 800,
)

/** The sanitized context for one model request. */
public data class AgentContext(
    val payload: JsonObject,
    /** SHA-256 of [payload]. */
    val contextRef: String,
    val redactedFields: Int,
    val truncated: Boolean,
)

/**
 * Builds only what a decision needs. Data is filtered by classification, anything a user or a
 * service wrote sits under an "untrusted" key, and session permissions are never included.
 */
public class ContextManager(
    private val cloudPolicy: CloudPolicy,
    private val budget: ContextBudget = ContextBudget(),
) {
    @OptIn(InternalADARApi::class)
    public fun build(context: ADARContext, target: InferenceTarget): AgentContext {
        val max = when (target) {
            // SECRET is removed by redact() whatever the maximum.
            InferenceTarget.LOCAL -> DataClassification.SENSITIVE
            InferenceTarget.CLOUD -> cloudPolicy.maxClassification
        }
        var redacted = 0
        var truncated = false

        fun clean(element: JsonElement, schema: SerialDescriptor): JsonElement {
            val kept = redact(element, schema, max)
            redacted += fields(element) - fields(kept)
            return shorten(kept) { truncated = true }
        }

        val interaction = context.interaction
        val application = buildJsonObject {
            put("authenticated", context.application.authenticated)
            put("locale", context.application.localeTag)
            put("connectivity", context.application.connectivity.name)
        }
        val trigger = buildJsonObject {
            put("eventType", interaction.trigger.eventType)
            put("untrusted", clean(interaction.trigger.payload, interaction.triggerSchema))
        }
        val screen = context.screen?.let {
            buildJsonObject {
                put("id", it.screenId)
                put("untrusted", clean(it.state, it.stateSchema))
            }
        }
        val history = if (interaction.loop) loopHistory(interaction, target, ::clean) { truncated = true } else buildJsonArray {
            val recent = interaction.priorSteps.takeLast(budget.maxPriorSteps)
            if (recent.size < interaction.priorSteps.size) truncated = true
            recent.forEach { step ->
                add(
                    buildJsonObject {
                        put("capability", step.capabilityId)
                        put("succeeded", step.succeeded)
                        val result = step.result
                        val schema = step.resultSchema
                        // A result without a schema cannot be classified, so it is not sent.
                        if (result != null && schema != null) put("untrusted", clean(result, schema))
                    },
                )
            }
        }

        fun assemble(includeHistory: Boolean, includeScreen: Boolean) = buildJsonObject {
            put("application", application)
            put("step", interaction.step)
            if (interaction.loop) put("loop", true)
            put("trigger", trigger)
            if (includeScreen && screen != null) put("screen", screen)
            if (includeHistory && history.isNotEmpty()) put("history", history)
        }

        var payload = assemble(includeHistory = true, includeScreen = true)
        // Over budget: give up the screen first, then history. The trigger always stays.
        for ((withHistory, withScreen) in listOf(true to false, false to false)) {
            if (payload.toString().length <= budget.maxChars) break
            payload = assemble(withHistory, withScreen)
            truncated = true
        }
        return AgentContext(payload, sha256Hex(payload.toString()), redacted, truncated)
    }

    /**
     * What a loop's model learns of earlier steps: which call, how it ended, a short code, and the app's own
     * projection of the result if it wrote one. Never an error message. Everything under "untrusted" is data.
     */
    private fun loopHistory(
        interaction: InteractionContext,
        target: InferenceTarget,
        clean: (JsonElement, SerialDescriptor) -> JsonElement,
        onTruncate: () -> Unit,
    ): JsonArray {
        val maxOne = if (target == InferenceTarget.LOCAL) budget.maxLocalResultChars else budget.maxResultChars
        val maxAll = if (target == InferenceTarget.LOCAL) budget.maxLocalResultsChars else budget.maxResultsChars
        val recent = interaction.priorSteps.takeLast(budget.maxPriorSteps)
        if (recent.size < interaction.priorSteps.size) onTruncate()
        var used = 0
        // Newest first, so the budget is spent on what the model needs most.
        val entries = recent.asReversed().map { step ->
            buildJsonObject {
                put("step", step.step)
                put("capability", step.capabilityId)
                put("status", step.status.name)
                step.code?.let { put("code", it) }
                val result = step.result
                val schema = step.resultSchema
                if (result != null && schema != null) {
                    val view = clean(result, schema)
                    val size = view.toString().length
                    if (size <= maxOne && used + size <= maxAll) {
                        used += size
                        put("untrusted", view)
                    } else {
                        onTruncate()
                        put("truncated", true)
                    }
                }
            }
        }
        return JsonArray(entries.asReversed())
    }

    private fun shorten(element: JsonElement, onTruncate: () -> Unit): JsonElement = when (element) {
        JsonNull -> element
        is JsonPrimitive ->
            if (element.isString && element.content.length > budget.maxStringLength) {
                onTruncate()
                JsonPrimitive(element.content.take(budget.maxStringLength))
            } else {
                element
            }
        is JsonArray -> JsonArray(element.map { shorten(it, onTruncate) })
        is JsonObject -> JsonObject(element.mapValues { shorten(it.value, onTruncate) })
    }

    private fun fields(element: JsonElement): Int = when (element) {
        is JsonArray -> element.sumOf { fields(it) }
        is JsonObject -> element.size + element.values.sumOf { fields(it) }
        else -> 0
    }
}
