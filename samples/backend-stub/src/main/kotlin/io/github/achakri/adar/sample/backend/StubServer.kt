package io.github.achakri.adar.sample.backend

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress

private const val TRANSACTIONS =
    """{"confidence":0.95,"actions":[{"type":"invoke","capabilityId":"account.getTransactions","arguments":{"accountId":"acc-1"}}]}"""
private const val DONE = """{"confidence":0.95,"actions":[]}"""

/** Binds to the loopback interface only. */
fun startStub(port: Int, onRequest: (headers: Set<String>, body: String) -> Unit = { _, _ -> }): HttpServer {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
    server.createContext("/inference") { exchange ->
        val body = exchange.requestBody.readBytes().decodeToString()
        onRequest(exchange.requestHeaders.keys.map { it.lowercase() }.toSet(), body)
        val asked = body.substringAfter("\"trigger\"")
        // "money" is a phrase the app's own keyword rule does not know, which shows the answer came from here.
        val wanted = "transaction" in asked || "money" in asked
        val reply = if ("\"step\":0" in body && wanted) TRANSACTIONS else DONE
        val bytes = reply.encodeToByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
    server.start()
    return server
}

fun main() {
    startStub(8787)
    println("Inference stub on http://127.0.0.1:8787/inference")
}
