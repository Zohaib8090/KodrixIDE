package com.kodrix.zohaib.lsp

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class LspSessionTest {
    /** Writes down every message and answers like a small server would. */
    private class FakeServer : LspConnection {
        val messages = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        var answers = true
        /** Like Intelephense on its first start: a file opened too early is not known until it is opened again. */
        var losesFirstOpen = false

        override suspend fun sendRequest(method: String, params: JsonElement): JsonObject? {
            messages += method to params.jsonObject
            if (!answers) return null
            return Json.parseToJsonElement(
                when (method) {
                    "initialize" -> """{"result":{"capabilities":{"completionProvider":{"triggerCharacters":["."]}}}}"""
                    else -> if (losesFirstOpen && messages.count { it.first.endsWith("didOpen") } < 2) """{"result":{"items":[]}}""" else """{"result":{"items":[{"label":"log"},{"broken":true},{"label":"warn"}]}}"""
                }
            ).jsonObject
        }

        override fun sendNotification(method: String, params: JsonElement) { messages += method to params.jsonObject }
        override fun stop() {}

        fun names() = messages.map { it.first.substringAfter('/') }
        fun last(name: String) = messages.last { it.first.endsWith(name) }.second
    }

    private val server = FakeServer()

    private fun withSession(test: suspend CoroutineScope.(LspSession) -> Unit) = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        try {
            withTimeout(5_000) { test(LspSession(server, scope)) }
        } finally {
            scope.cancel()
        }
    }

    private suspend fun until(condition: () -> Boolean) { while (!condition()) delay(5) }

    @Test fun greetsBeforeAnythingElse() = withSession { session ->
        session.open("/p/a.js", "javascript", "a")
        assertNull(session.start("/p", 1))
        until { "didOpen" in server.names() }
        assertEquals(listOf("initialize", "initialized", "didOpen"), server.names())
        assertEquals(setOf('.'), session.triggerCharacters)
    }

    @Test fun completionFollowsTheTextItIsAbout() = withSession { session ->
        session.start("/p", 1)
        session.open("/p/a.js", "javascript", "")
        val items = session.complete("/p/a.js", "console.", 8)
        assertEquals(listOf("log", "warn"), items.map { it.label })
        val names = server.names()
        assertTrue(names.indexOf("completion") > names.indexOf("didOpen"))
        val request = server.last("completion")
        assertEquals(8, request["position"]!!.jsonObject["character"]!!.jsonPrimitive.int)
        assertEquals(".", request["context"]!!.jsonObject["triggerCharacter"]!!.jsonPrimitive.content)
        val sent = (server.messages.lastOrNull { it.first.endsWith("didChange") }?.second?.get("contentChanges")?.jsonArray?.last()?.jsonObject
            ?: server.last("didOpen")["textDocument"]!!.jsonObject)["text"]!!.jsonPrimitive.content
        assertEquals("console.", sent)
    }

    @Test fun opensAFileAgainThatTheServerLost() {
        server.losesFirstOpen = true
        runBlocking {
            val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
            try {
                withTimeout(5_000) {
                    val session = LspSession(server, scope, listOf(20))
                    session.start("/p", 1)
                    session.open("/p/a.js", "javascript", "console.")
                    while (session.complete("/p/a.js", "console.", 8).isEmpty()) delay(10)
                }
            } finally {
                scope.cancel()
            }
        }
        assertEquals(listOf("didOpen", "didClose", "didOpen"), server.names().filter { it == "didOpen" || it == "didClose" })
    }

    @Test fun versionsOnlyGoUp() = withSession { session ->
        session.start("/p", 1)
        session.open("/p/a.js", "javascript", "0")
        for (i in 1..50) { session.change("/p/a.js", "$i"); if (i % 10 == 0) delay(5) }
        until { server.messages.any { it.first.endsWith("didChange") && it.second["contentChanges"].toString().contains("\"50\"") } }
        val versions = server.messages.mapNotNull { it.second["textDocument"]?.jsonObject?.get("version")?.jsonPrimitive?.int }
        assertEquals(versions.distinct().sorted(), versions)
    }

    @Test fun closedFilesStayQuiet() = withSession { session ->
        session.start("/p", 1)
        session.open("/p/a.js", "javascript", "a")
        until { "didOpen" in server.names() }
        session.close("/p/a.js")
        session.change("/p/a.js", "b")
        until { "didClose" in server.names() }
        assertEquals(emptyList(), session.complete("/p/a.js", "b", 1))
        assertFalse("didChange" in server.names())
    }

    @Test fun saysWhenTheServerDoesNotAnswer() = withSession { session ->
        server.answers = false
        assertNotNull(session.start("/p", 1))
        assertFalse(session.isReady)
    }

    @Test fun addressesSurviveSpacesAndAccents() {
        val path = "/data/my project/caf\u00e9 #1.js"
        assertFalse(' ' in fileUri(path))
        assertEquals(path, pathOfUri(fileUri(path)))
        assertEquals("/a/b c", pathOfUri("file:///a/b%20c"))
    }
}
