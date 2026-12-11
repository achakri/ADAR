package io.github.achakri.adar.contracts

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private val json = ADARProtocol.json

class ContractsTest {
    private fun <T> roundTrip(serializer: KSerializer<T>, value: T) =
        assertEquals(value, json.decodeFromString(serializer, json.encodeToString(serializer, value)))

    private fun discriminator(error: ADARError) =
        json.encodeToJsonElement(ADARError.serializer(), error).jsonObject["type"]!!.jsonPrimitive.content

    private val destination = Destination("account", JsonObject(emptyMap()))

    @Test
    fun serializableTypesRoundTrip() {
        roundTrip(ADAREventEnvelope.serializer(), ADAREventEnvelope("e", "c", 1, EventSource.SYSTEM, null, "t", JsonNull, 1))
        roundTrip(ADARSession.serializer(), ADARSession.Anonymous(2))
        roundTrip(ADARSession.serializer(), ADARSession.Authenticated(1, "s", setOf("p"), 5, null))
        roundTrip(NavigationState.serializer(), NavigationState(listOf(BackStackEntry("i", destination))))
        listOf(
            NavigationRequest.Push(destination), NavigationRequest.Replace(destination), NavigationRequest.Pop,
            NavigationRequest.PopTo("i", true), NavigationRequest.ResetTo(destination),
        ).forEach { roundTrip(NavigationRequest.serializer(), it) }
        listOf(
            ADARCommand.Invoke("a.b", JsonNull, 1), ADARCommand.Navigate(NavigationRequest.Pop),
            ADARCommand.EmitScreenEvent("i", "t", JsonObject(emptyMap())),
        ).forEach { roundTrip(ADARCommand.serializer(), it) }
        roundTrip(CapabilityResult.serializer(String.serializer()), CapabilityResult.Success("ok"))
        roundTrip(CapabilityResult.serializer(String.serializer()), CapabilityResult.Failure(ADARError.NetworkUnavailable()))
    }

    @Test
    fun errorDiscriminatorsAreStable() {
        val errors = mapOf(
            "inferenceUnavailable" to ADARError.InferenceUnavailable(null, "r"),
            "invalidModelOutput" to ADARError.InvalidModelOutput(null, emptyList()),
            "capabilityFailed" to ADARError.CapabilityExecutionFailed("c", "x", false),
            "unauthorized" to ADARError.UnauthorizedOperation("s", DenialReason.NOT_AUTHENTICATED),
            "stale" to ADARError.StaleStateUpdate("i", 1, 2),
            "timeout" to ADARError.ExecutionTimeout("o", 1, false),
            "cancelled" to ADARError.OperationCancelled("c", CancellationScope.UI),
            "unsupported" to ADARError.UnsupportedEvent("t", null),
            "network" to ADARError.NetworkUnavailable(),
            "schema" to ADARError.SchemaValidationFailed("s", "d"),
        )
        errors.forEach { (name, error) ->
            assertEquals(name, discriminator(error))
            roundTrip(ADARError.serializer(), error)
        }
    }

    @Test
    fun unknownKeysAreRejected() {
        assertFailsWith<SerializationException> {
            json.decodeFromString(Destination.serializer(), """{"id":"a","params":{},"extra":1}""")
        }
    }

    @Serializable
    data class Item(@Classified(DataClassification.PUBLIC) val label: String, val owner: String)

    @Serializable
    data class Record(
        @Classified(DataClassification.PUBLIC) val items: List<Item>,
        @Classified(DataClassification.SECRET) val token: String,
        val unannotated: String,
    )

    @Test
    fun redactDropsUnannotatedAndSecretAndRecursesIntoLists() {
        val value = json.encodeToJsonElement(Record.serializer(), Record(listOf(Item("l", "o")), "t", "u"))
        val atInternal = redact(value, Record.serializer().descriptor, DataClassification.INTERNAL).jsonObject
        assertEquals(setOf("items"), atInternal.keys)
        assertEquals(setOf("label"), atInternal["items"]!!.jsonArray.single().jsonObject.keys)
        val atSecret = redact(value, Record.serializer().descriptor, DataClassification.SECRET).jsonObject
        assertEquals(setOf("items", "unannotated"), atSecret.keys)
    }
}
