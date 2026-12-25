package com.kodrix.zohaib.agent

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AiHttpClientTest {
    private val ask = listOf(ChatMessage("user", "hi"))

    private fun server(port: Int = 0, status: Int = 200, hold: Long = 0, vararg lines: String): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", port), 0).apply {
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            createContext("/providers") { x ->
                val b = if (x.requestMethod == "GET") """{"providers":[{"id":"a","label":"A","protocol":"openai","models":["m"],"enabled":true,"supportsReasoning":false}]}""" else "{}"
                x.sendResponseHeaders(200, b.length.toLong()); x.responseBody.use { it.write(b.toByteArray()) }
            }
            createContext("/v1/chat/completions") { x ->
                x.requestBody.readBytes()
                x.sendResponseHeaders(status, 0)
                x.responseBody.use { o -> lines.forEach { o.write((it + "\n\n").toByteArray()); o.flush() }; Thread.sleep(hold) }
            }
            start()
        }

    private fun HttpServer.client() = AiHttpClient("http://127.0.0.1:${address.port}")
    private val hello = """data: {"choices":[{"delta":{"content":"hello"},"finish_reason":"stop"}]}"""

    @Test
    fun streamsAnAnswerAndListsProviders() = runBlocking {
        val s = server(lines = arrayOf(hello, "data: [DONE]"))
        assertEquals("hello", s.client().chat("a", "m", ask, emptyList()) {}.content)
        assertEquals(listOf("a"), s.client().listProviders().map { it.id })
        s.stop(0)
    }

    @Test
    fun aCutAnswerIsNotTakenForAWholeOne() = runBlocking {
        val s = server(lines = arrayOf(hello))
        assertTrue(assertFailsWith<ModelException> { s.client().chat("a", "m", ask, emptyList()) {} }.isTemporary)
        s.stop(0)
    }

    @Test
    fun errorsKeepTheProvidersStatus() = runBlocking {
        val s = server(status = 502, lines = arrayOf("""{"error":"DeepSeek: wrong key","status":401}"""))
        val e = assertFailsWith<ModelException> { s.client().chat("a", "m", ask, emptyList()) {} }
        assertEquals(401 to "DeepSeek: wrong key", e.status to e.message)
        s.stop(0)
    }

    @Test
    fun stopDoesNotWaitForTheModel() = runBlocking {
        val s = server(hold = 20_000, lines = arrayOf(hello))
        var got = ""
        val job = CoroutineScope(Dispatchers.Default).launch { s.client().chat("a", "m", ask, emptyList()) { got += it } }
        while (got.isEmpty()) delay(10)
        val t = System.nanoTime()
        job.cancelAndJoin()
        assertTrue(System.nanoTime() - t < 2_000_000_000, "stop took too long")
        s.stop(0)
    }

    @Test
    fun aServerThatWentToSleepIsStartedAgain() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        var s: HttpServer? = null
        val client = AiHttpClient("http://127.0.0.1:$port", restartServer = { s = server(port, lines = arrayOf(hello, "data: [DONE]")); true })
        assertEquals("hello", client.chat("a", "m", ask, emptyList()) {}.content)
        s!!.stop(0)
    }
}
