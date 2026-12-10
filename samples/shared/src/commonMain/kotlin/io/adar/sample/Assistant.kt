package io.adar.sample

import io.adar.capabilities.AgentExposure
import io.adar.capabilities.Capability
import io.adar.capabilities.CapabilityContext
import io.adar.capabilities.CapabilityDescriptor
import io.adar.capabilities.CapabilityProvider
import io.adar.contracts.ADARProtocol
import io.adar.contracts.ADARScreenEvent
import io.adar.contracts.ADARScreenState
import io.adar.contracts.CapabilityKey
import io.adar.contracts.CapabilityResult
import io.adar.contracts.DestinationKey
import io.adar.contracts.SideEffect
import io.adar.inference.InferenceResult
import io.adar.inference.LocalInferenceProvider
import io.adar.inference.MockInferenceProvider
import io.adar.inference.ProviderInfo
import io.adar.inference.ProviderKind
import io.adar.runtime.IntentRule
import io.adar.state.StateProjector
import io.adar.state.StateTransition
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class TransactionsRequest(val accountId: String)

@Serializable
data class Transaction(val id: String, val label: String, val amount: Money)

object TransactionKeys {
    val list = CapabilityKey(
        "account.getTransactions",
        TransactionsRequest.serializer(),
        ListSerializer(Transaction.serializer()),
    )
}

class TransactionCapabilities : CapabilityProvider {
    override val capabilities: List<Capability<*, *>> = listOf(
        object : Capability<TransactionsRequest, List<Transaction>> {
            override val descriptor = CapabilityDescriptor(
                TransactionKeys.list, "List the recent transactions of an account", SideEffect.READ_ONLY,
                // The only capability a model may propose. Everything else is hidden from it.
                agentExposure = AgentExposure.PROPOSABLE,
            )

            override suspend fun execute(input: TransactionsRequest, context: CapabilityContext) =
                CapabilityResult.Success(
                    listOf(
                        Transaction("t1", "Coffee", Money(-350, "EUR")),
                        Transaction("t2", "Salary", Money(250_000, "EUR")),
                    ),
                )
        },
    )
}

// ---- assistant screen ----

val AssistantDestination = DestinationKey("assistant", Unit.serializer())

@Serializable
data class AssistantState(
    @Transient val thinking: Boolean = false,
    val reply: String? = null,
    val transactions: List<Transaction> = emptyList(),
) : ADARScreenState

@Serializable
sealed class AssistantEvent : ADARScreenEvent {
    @Serializable @SerialName("assistant.ask") data class Ask(val text: String) : AssistantEvent()
    @Serializable @SerialName("assistant.reply") data class Reply(val text: String) : AssistantEvent()
    @Serializable @SerialName("assistant.transactions")
    data class TransactionsLoaded(val transactions: List<Transaction>) : AssistantEvent()
    @Serializable @SerialName("assistant.done") data object Done : AssistantEvent()
    @Serializable @SerialName("assistant.unavailable") data object Unavailable : AssistantEvent()
}

val AssistantReducer = StateProjector<AssistantState, AssistantEvent> { state, event ->
    StateTransition(
        when (event) {
            is AssistantEvent.Ask -> AssistantState(thinking = true)
            is AssistantEvent.Reply -> state.copy(reply = event.text)
            is AssistantEvent.TransactionsLoaded -> state.copy(transactions = event.transactions)
            AssistantEvent.Done -> state.copy(thinking = false)
            AssistantEvent.Unavailable -> state.copy(
                thinking = false,
                reply = "I could not do that. Try \"show my transactions\".",
            )
        },
    )
}

private fun JsonObject.text(vararg path: String): String? {
    var current: JsonObject = this
    path.dropLast(1).forEach { current = current[it] as? JsonObject ?: return null }
    return (current[path.last()] as? JsonPrimitive)?.content
}

/** Works with no model at all: plain keyword matching in application code. */
val TransactionsRule = IntentRule { event, _ ->
    val text = (event.payload as? JsonObject)?.text("text")?.lowercase()
    if (event.eventType == "assistant.ask" && text != null && "transaction" in text) {
        listOf(TransactionKeys.list.command(TransactionsRequest("acc-1")))
    } else {
        null
    }
}

/** A scripted stand-in for an on-device model, so the sample runs without any AI. */
fun sampleModel(latencyMillis: Long = 300): LocalInferenceProvider {
    val info = ProviderInfo("sample-model", ProviderKind.MOCK, "1")
    return MockInferenceProvider(info) { request ->
        delay(latencyMillis)
        val asked = request.input.text("trigger", "untrusted", "text").orEmpty().lowercase()
        val first = request.input.text("step") == "0"
        val actions = when {
            "transaction" in asked && first ->
                """[{"type":"invoke","capabilityId":"account.getTransactions","arguments":{"accountId":"acc-1"}}]"""
            "transaction" in asked ->
                """[{"type":"emit","eventType":"assistant.reply","payload":{"text":"Here are your latest transactions"}}]"""
            "savings" in asked && first ->
                """[{"type":"navigate","destinationId":"account","params":{"accountId":"acc-2"}}]"""
            else -> "[]"
        }
        InferenceResult.Success(
            ADARProtocol.json.parseToJsonElement("""{"confidence":0.9,"actions":$actions}"""),
            info,
            latencyMillis,
        )
    }
}
