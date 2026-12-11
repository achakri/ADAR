package io.github.achakri.adar.inference

import io.github.achakri.adar.contracts.ADARError
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class InferenceTest {
    private val request = InferenceRequest(
        "r", InferenceTask.PLAN, "t", 1, "i", JsonObject(emptyMap()), JsonObject(emptyMap()), timeout = 1.seconds,
    )

    private fun provider(id: String, succeed: Boolean) = MockInferenceProvider(ProviderInfo(id, ProviderKind.MOCK, null)) {
        val info = ProviderInfo(id, ProviderKind.MOCK, null)
        if (succeed) {
            InferenceResult.Success(JsonPrimitive(id), info, 0)
        } else {
            InferenceResult.Failure(ADARError.NetworkUnavailable(), info)
        }
    }

    @Test
    fun fallbackUsesProvidersInOrder() = runTest {
        val first = provider("a", succeed = false)
        val second = provider("b", succeed = true)
        val third = provider("c", succeed = true)
        val result = FallbackInferenceProvider(listOf(first, second, third)).generate(request)
        assertEquals("b", assertIs<InferenceResult.Success>(result).info.id)
        assertTrue(third.requests.isEmpty())
    }

    @Test
    fun cancellingReachesTheNativeEngine() = runTest {
        var cancelled = false
        val engine = object : NativeInferenceEngine {
            override val info = ProviderInfo("native", ProviderKind.LOCAL, null)
            override fun isAvailable() = true
            override fun generate(requestJson: String, callback: NativeInferenceCallback) =
                NativeCancellable { cancelled = true }
        }
        val result = NativeLocalInferenceProvider(engine).generate(request)
        assertIs<ADARError.ExecutionTimeout>(assertIs<InferenceResult.Failure>(result).error)
        assertTrue(cancelled)
    }

    @Test
    fun aNativeAnswerThatIsNotAnObjectIsInvalid() = runTest {
        val engine = object : NativeInferenceEngine {
            override val info = ProviderInfo("native", ProviderKind.LOCAL, null)
            override fun isAvailable() = true
            override fun generate(requestJson: String, callback: NativeInferenceCallback): NativeCancellable {
                callback.onSuccess("sorry")
                return NativeCancellable { }
            }
        }
        val result = NativeLocalInferenceProvider(engine).generate(request)
        assertIs<ADARError.InvalidModelOutput>(assertIs<InferenceResult.Failure>(result).error)
    }

    @Serializable
    sealed class Action {
        @Serializable @SerialName("go") data class Go(val where: String, val fast: Boolean = false) : Action()
    }

    @Serializable
    data class Plan(val confidence: Double, val actions: List<Action>, val tags: List<Mode>, val note: String?)

    @Serializable
    enum class Mode { A, B }

    @Test
    fun schemaDescribesSealedEnumListAndNullable() {
        val schema = Plan.serializer().descriptor.toJsonSchema().toString()
        assertTrue(""""required":["confidence","actions","tags"]""" in schema, schema)
        assertTrue(""""oneOf"""" in schema, schema)
        assertTrue(""""const":"go"""" in schema, schema)
        assertTrue(""""required":["type","where"]""" in schema, schema)
        assertTrue(""""enum":["A","B"]""" in schema, schema)
    }
}
