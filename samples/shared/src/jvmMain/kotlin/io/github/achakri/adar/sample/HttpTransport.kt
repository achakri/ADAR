package io.github.achakri.adar.sample

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI

private const val TIMEOUT_MILLIS = 4_000

actual fun httpTransport(url: String): BackendTransport = BackendTransport { body, headers ->
    withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            connection.outputStream.use { it.write(body.encodeToByteArray()) }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            BackendResponse(status, stream?.readBytes()?.decodeToString().orEmpty())
        } finally {
            connection.disconnect()
        }
    }
}
