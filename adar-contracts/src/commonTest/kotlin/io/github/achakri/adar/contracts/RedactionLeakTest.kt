package io.github.achakri.adar.contracts

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlin.jvm.JvmInline
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RedactionLeakTest {
    @Serializable
    @JvmInline
    @Classified(DataClassification.SECRET)
    value class Token(val value: String)

    @Serializable
    @Classified(DataClassification.SENSITIVE)
    enum class Diagnosis { PRIVATE_THING }

    @Serializable
    data class Holder(val token: Token, val tokens: List<Token>, val diagnosis: Diagnosis)

    private fun <T> out(serializer: KSerializer<T>, value: T, max: DataClassification) =
        redact(ADARProtocol.json.encodeToJsonElement(serializer, value), serializer.descriptor, max).toString()

    @Test
    fun valuesOutsideAnyPropertyAreUnclassifiedSoPersonal() {
        val internal = DataClassification.INTERNAL
        assertFalse("jane" in out(String.serializer(), "jane", internal))
        assertFalse("jane" in out(ListSerializer(String.serializer()), listOf("jane"), internal))
        assertFalse("jane" in out(MapSerializer(String.serializer(), Int.serializer()), mapOf("jane" to 1), internal))
        assertTrue("jane" in out(String.serializer(), "jane", DataClassification.PERSONAL))
    }

    @Test
    fun aTypesClassificationIsHonoured() {
        val holder = Holder(Token("s3cret"), listOf(Token("s3cret")), Diagnosis.PRIVATE_THING)
        val local = out(Holder.serializer(), holder, DataClassification.SENSITIVE)
        assertFalse("s3cret" in local, local)
        assertTrue("PRIVATE_THING" in local, local)
        assertFalse("PRIVATE_THING" in out(Holder.serializer(), holder, DataClassification.PERSONAL))
        assertFalse("s3cret" in out(Token.serializer(), Token("s3cret"), DataClassification.SECRET))
    }
}
