package com.kodrix.zohaib.agent

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProvidersTest {
    private val ask = listOf(ChatMessage("system", "Rules"), ChatMessage("user", "hi"))
    private val tool = StandardTools.all.first().definition()

    private class Memory : ProviderVault { var text: String? = null; override fun read() = text; override fun write(text: String) { this.text = text } }
    private class Request(val path: String, val key: String?, val body: JsonObject)
    private class Reply(val status: Int = 200, val hold: Long = 0, vararg val lines: String)

    /** A service that lists two models and gives [replies] in turn. */
    private class Service(vararg replies: Reply) : AutoCloseable {
        val seen = mutableListOf<Request>()
        private val queue = replies.toMutableList()
        private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            createContext("/v1/") { x ->
                val body = x.requestBody.bufferedReader().readText()
                val key = x.requestHeaders.getFirst("x-api-key") ?: x.requestHeaders.getFirst("Authorization")
                if (x.requestURI.path == "/v1/models") {
                    val ok = key?.endsWith("good") == true
                    val b = (if (ok) """{"data":[{"id":"big","context_length":50000,"supported_parameters":["tools"]},{"id":"dumb","supported_parameters":["seed"]},{"id":"text-embedding-3"},{"id":"models/other"}]}""" else """{"error":{"message":"bad key good-ish"}}""").toByteArray()
                    x.sendResponseHeaders(if (ok) 200 else 401, b.size.toLong()); x.responseBody.use { it.write(b) }
                    return@createContext
                }
                synchronized(seen) { seen.add(Request(x.requestURI.path, key, agentJson.parseToJsonElement(body) as JsonObject)) }
                val r = synchronized(queue) { queue.removeAt(0) }
                x.sendResponseHeaders(r.status, 0)
                x.responseBody.use { o -> r.lines.forEach { o.write((it + "\n\n").toByteArray()); o.flush() }; Thread.sleep(r.hold) }
            }
            start()
        }
        val url = "http://127.0.0.1:${http.address.port}/v1"
        override fun close() = http.stop(0)
    }

    private val hello = """data: {"choices":[{"delta":{"content":"hello"},"finish_reason":"stop"}]}"""
    private fun client(s: Service, format: ApiFormat = ApiFormat.OPENAI, vault: ProviderVault = Memory()) =
        ProviderClient(vault).also { c -> runBlocking { c.connect(ProviderSetup("a", "Test", format, s.url + "/", " good ")) } }

    @Test
    fun aKeyIsCheckedAndKeptAndModelsWithoutToolsAreLeftOut() = runBlocking {
        Service(Reply(200, 0, hello, """data: {"choices":[],"usage":{"prompt_tokens":100,"completion_tokens":5,"prompt_tokens_details":{"cached_tokens":80}}}""", "data: [DONE]")).use { s ->
            val vault = Memory()
            val e = assertFailsWith<ModelException> { ProviderClient(vault).connect(ProviderSetup("a", "Test", ApiFormat.OPENAI, s.url, "bad")) }
            assertTrue(e.status == 401 && "didn't accept the key" in e.message!! && "bad" !in e.message!!.substringAfter("key:"), e.message)
            assertEquals(null, vault.text)
            client(s, vault = vault)
            val again = ProviderClient(vault)
            assertEquals(listOf("big", "other"), again.infos().single().models)
            assertEquals(50_000 to null, again.window("a", "big") to again.window("a", "other"))
            val r = again.chat("a", "big", ask, listOf(tool)) {}
            assertEquals("hello" to TokenUse(100, 80, 5), r.content to r.usage)
            assertEquals("Bearer good", s.seen.single().key)
            again.remove("a")
            assertTrue("good" !in vault.text!!)
        }
    }

    @Test
    fun aServerThatDoesNotCountTokensStillWorks() = runBlocking {
        Service(Reply(400, 0, """{"error":{"message":"Unknown field stream_options"}}"""), Reply(200, 0, hello)).use { s ->
            assertEquals("hello", client(s).chat("a", "big", ask, emptyList()) {}.content)
            assertTrue("stream_options" in s.seen[0].body && "stream_options" !in s.seen[1].body)
        }
    }

    @Test
    fun aCutAnswerIsNotTakenForAWholeOneAndErrorsAreExplained() = runBlocking {
        Service(Reply(200, 0, """data: {"choices":[{"delta":{"content":"hel"}}]}"""), Reply(402, 0, """{"error":{"message":"Insufficient credits"}}"""), Reply(200, 0, """data: {"error":{"code":429,"message":"slow"}}""")).use { s ->
            val c = client(s)
            assertTrue(assertFailsWith<ModelException> { c.chat("a", "big", ask, emptyList()) {} }.isTemporary)
            assertTrue("no credit left" in assertFailsWith<ModelException> { c.chat("a", "big", ask, emptyList()) {} }.message!!)
            assertEquals(429, assertFailsWith<ModelException> { c.chat("a", "big", ask, emptyList()) {} }.status)
        }
    }

    @Test
    fun stopDoesNotWaitForTheModel() = runBlocking {
        Service(Reply(200, 20_000, """data: {"choices":[{"delta":{"content":"hel"}}]}""")).use { s ->
            val c = client(s)
            var got = ""
            val job = CoroutineScope(Dispatchers.Default).launch { c.chat("a", "big", ask, emptyList()) { got += it } }
            while (got.isEmpty()) delay(10)
            val t = System.nanoTime()
            job.cancelAndJoin()
            assertTrue(System.nanoTime() - t < 2_000_000_000, "stop took too long")
        }
    }

    @Test
    fun keysTravelOnlyToSafeAddresses() {
        for (u in listOf("https://x.com/v1", "http://localhost:11434/v1", "http://127.0.0.1:8080")) assertEquals(null, ProviderClient.checkAddress(u), u)
        for (u in listOf("http://x.com/v1", "x.com", "ftp://localhost", "http://192.168.1.5", "http://localhost.evil.com", "")) assertTrue(ProviderClient.checkAddress(u) != null, u)
    }

    private fun sse(vararg json: String) = json.map { "event: x\ndata: $it" }.toTypedArray()

    @Test
    fun anthropicGetsItsThinkingBackUnchangedAndReusesItsCache() = runBlocking {
        val first = Reply(200, 0, *sse(
            """{"type":"message_start","message":{"usage":{"input_tokens":10,"cache_creation_input_tokens":90,"cache_read_input_tokens":0,"output_tokens":1}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"SIG"}}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Looking"}}""",
            """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"t1","name":"list_files","input":{}}}""",
            """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"path\":"}}""",
            """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"\".\"}"}}""",
            """{"type":"content_block_start","index":3,"content_block":{"type":"tool_use","id":"t2","name":"list_files","input":{}}}""",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":20}}""", """{"type":"message_stop"}""",
        ))
        val last = Reply(200, 0, *sse("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":"Done"}}""", """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""", """{"type":"message_stop"}"""))
        val refused = Reply(400, 0, """{"type":"error","error":{"type":"invalid_request_error","message":"messages.1: thinking block is not valid here"}}""")
        Service(first, last, refused, last).use { s ->
            val p = TestProject().apply { put("a.txt", "x") }
            val c = client(s, ApiFormat.ANTHROPIC)
            var used = TokenUse()
            val events = object : AgentEvents by p { override fun used(tokens: TokenUse) { used += tokens } }
            AgentLoop(c, "a", "big", StandardTools.all, p.policy, { p.mode }, p.context, events, p.history, retryDelayMs = 1).run("look")
            assertEquals("Done", p.history.last().content)
            assertEquals(TokenUse(100, 0, 20), used)

            val (one, two) = s.seen
            assertEquals("good", one.key)
            assertEquals("/v1/messages", one.path)
            assertEquals(one.body["system"], two.body["system"]); assertEquals(one.body["tools"], two.body["tools"])
            val turns = (two.body["messages"] as JsonArray).map { it as JsonObject }
            assertEquals(listOf("user", "assistant", "user"), turns.map { it["role"].textOrNull() })
            val back = (turns[1]["content"] as JsonArray).map { it as JsonObject }
            assertEquals(listOf("thinking", "text", "tool_use", "tool_use"), back.map { it["type"].textOrNull() })
            assertEquals("SIG", back[0]["signature"].textOrNull())
            assertEquals(".", (back[2]["input"] as JsonObject)["path"].textOrNull())
            val results = (turns[2]["content"] as JsonArray).map { it as JsonObject }
            assertEquals(listOf("t1", "t2"), results.map { it["tool_use_id"].textOrNull() })
            assertTrue("cache_control" !in results[0] && "cache_control" in results[1])

            // The chat was saved and opened again; the service refuses the old thinking once.
            val saved = SessionStore(java.io.File(p.dir, "s")).run { save(SavedSession(SessionInfo("x", "", "", 0), history = p.history)); load("x")!! }
            assertEquals(p.history.toList(), saved.history)
            AgentLoop(c, "a", "big", StandardTools.all, p.policy, { p.mode }, p.context, p, saved.history.toMutableList(), retryDelayMs = 1).run("again")
            assertTrue("SIG" in s.seen[2].body.toString() && "SIG" !in s.seen[3].body.toString() && "Looking" in s.seen[3].body.toString())
        }
    }
}
