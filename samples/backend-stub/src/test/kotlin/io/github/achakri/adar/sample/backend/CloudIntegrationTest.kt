package io.github.achakri.adar.sample.backend

import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.inference.InferenceRequest
import io.github.achakri.adar.inference.InferenceResult
import io.github.achakri.adar.inference.InferenceTask
import io.github.achakri.adar.sample.BackendInferenceProvider
import io.github.achakri.adar.sample.BackendResponse
import io.github.achakri.adar.sample.BackendTransport
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private fun http(port: Int) = BackendTransport { body, headers ->
    val connection = URI("http://127.0.0.1:$port/inference").toURL().openConnection() as HttpURLConnection
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.connectTimeout = 2_000
    connection.readTimeout = 2_000
    headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
    connection.outputStream.use { it.write(body.encodeToByteArray()) }
    BackendResponse(connection.responseCode, connection.inputStream.readBytes().decodeToString())
}

private val request = InferenceRequest(
    "r", InferenceTask.PLAN, "adar.plan", 1, "instructions", JsonObject(emptyMap()), JsonObject(emptyMap()),
    timeout = 5.seconds,
)

class CloudIntegrationTest {
    @Test
    fun theProviderTalksToTheProxyAndSendsNoCredential() = runBlocking {
        var seen = emptySet<String>()
        val server = startStub(0) { headers, _ -> seen = headers }
        try {
            val result = BackendInferenceProvider(http(server.address.port)).generate(request)
            assertIs<InferenceResult.Success>(result)
            assertTrue("content-type" in seen)
            assertTrue(seen.none { "authorization" in it || "api-key" in it || "apikey" in it }, "$seen")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun failuresAreTyped() = runBlocking {
        suspend fun error(transport: BackendTransport) =
            assertIs<InferenceResult.Failure>(BackendInferenceProvider(transport).generate(request)).error

        val server = startStub(0)
        val port = server.address.port
        server.stop(0)
        assertIs<ADARError.NetworkUnavailable>(error(http(port)))
        assertIs<ADARError.InferenceUnavailable>(error { _, _ -> BackendResponse(503, "") })
        val garbled = error { _, _ -> BackendResponse(200, "<html>") }
        assertIs<ADARError.InvalidModelOutput>(garbled)
        assertEquals("backend-proxy", garbled.providerId)
    }
}
