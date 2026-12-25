package com.kodrix.zohaib.agent

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClaudeCodeTest {
    private class Seen : CliEvents {
        val log = mutableListOf<String>()
        val streamed = StringBuilder()
        var answer = CliAnswer.YES
        var plan = emptyList<PlanStep>()
        var onApprove: suspend () -> Unit = {}
        override fun textDelta(text: String) { streamed.append(text) }
        override fun text(text: String) { log.add("text $text") }
        override fun toolStarted(callId: String, tool: String, summary: String) { log.add("start $tool $summary") }
        override fun toolFinished(callId: String, ok: Boolean, output: String) { log.add("end $ok ${output.trim()}") }
        override fun plan(steps: List<PlanStep>) { plan = steps }
        override fun beforeEdit(file: File) { log.add("before ${file.name} ${file.exists()}") }
        override suspend fun approve(tool: String, summary: String, reason: String, args: JsonObject, canRemember: Boolean): CliAnswer { log.add("approve $tool $summary"); onApprove(); return answer }
        override suspend fun ask(question: String, options: List<String>): String { log.add("ask $question"); return options.last() }
    }

    private val dir = Files.createTempDirectory("kodrix-cli").toFile().canonicalFile

    /** A stand-in program: prints what the script says, and keeps what it was sent and how it was started. */
    private fun fake(script: String) = ClaudeCode { args, folder ->
        File(dir, "args").writeText(args.joinToString("\n"))
        ProcessBuilder("/bin/sh", "-c", "echo __kodrix_pid=\$\$\nget() { IFS= read -r l; printf '%s\\n' \"\$l\" >> '$dir/in'; }\nget; get\n$script").directory(folder)
    }

    private fun sent(i: Int) = agentJson.parseToJsonElement(File(dir, "in").readLines()[i]) as JsonObject
    private val done = """echo '{"type":"result","subtype":"success","is_error":false,"session_id":"s1","usage":{"input_tokens":5,"cache_read_input_tokens":90,"cache_creation_input_tokens":5,"output_tokens":7}}'"""

    @Test
    fun aTurnWithPermissionsQuestionsAndAPlan() = runBlocking {
        val seen = Seen().apply { answer = CliAnswer.ALWAYS }
        val r = fake("""
            echo 'not json'
            echo '{"type":"stream_event","session_id":"s1","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"Hel"}}}'
            echo '{"type":"assistant","session_id":"s1","message":{"content":[{"type":"text","text":"Hello"},{"type":"tool_use","id":"a","name":"Bash","input":{"command":"ls"}},{"type":"tool_use","id":"b","name":"TodoWrite","input":{"todos":[{"content":"One","status":"completed"},{"content":"Two","status":"in_progress"}]}}]}}'
            echo '{"type":"control_request","request_id":"r1","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{"command":"ls"},"permission_suggestions":[{"type":"addRules","rules":[{"toolName":"Bash","ruleContent":"ls"}],"behavior":"allow","destination":"localSettings"},{"type":"setMode","mode":"acceptEdits","destination":"session"}]}}'
            get
            echo '{"type":"control_request","request_id":"r2","request":{"subtype":"hook_callback","callback_id":"before-edit","input":{"tool_input":{"file_path":"$dir/new.txt"}}}}'
            get
            echo '{"type":"control_request","request_id":"r3","request":{"subtype":"can_use_tool","tool_name":"AskUserQuestion","input":{"questions":[{"question":"Which?","options":[{"label":"A"},{"label":"B"}]}]}}}'
            get
            echo '{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"a","content":"x.txt"}]}}'
            $done
        """.trimIndent()).turn(CliTurn("hi", dir, { AgentMode.EDIT }, conversation = "s0", otherFolders = listOf(File("/other"))), seen)

        assertEquals("s1", r.conversation)
        assertEquals(null, r.error)
        assertEquals(TokenUse(100, 90, 7), r.usage)
        assertEquals("Hel", seen.streamed.toString())
        assertEquals(listOf(PlanStep.State.DONE, PlanStep.State.DOING), seen.plan.map { it.state })
        assertEquals(setOf("text Hello", "start run_command ls", "approve run_command ls", "before new.txt false", "ask Which?", "end true x.txt"), seen.log.toSet())
        val args = File(dir, "args").readText()
        assertTrue("--resume\ns0" in args && "--permission-mode\nacceptEdits" in args && "--add-dir\n/other" in args && "skip-permissions" !in args)
        assertEquals("hi", (sent(1)["message"] as JsonObject)["content"].textOrNull())
        fun answer(i: Int) = (sent(i)["response"] as JsonObject).let { it["request_id"].textOrNull() to it["response"] as JsonObject }
        val rule = (answer(2).second["updatedPermissions"] as JsonArray).single() as JsonObject
        assertEquals("session", rule["destination"].textOrNull())
        assertEquals("r2", answer(3).first)
        assertEquals("B", ((answer(4).second["updatedInput"] as JsonObject)["answers"] as JsonObject)["Which?"].textOrNull())
    }

    @Test
    fun refusalSignInAndCrash() = runBlocking {
        val seen = Seen().apply { answer = CliAnswer.NO }
        fake("""echo '{"type":"control_request","request_id":"r","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{"command":"rm x"}}}'; get; $done""")
            .turn(CliTurn("x", dir, { AgentMode.ASK }), seen)
        assertEquals("deny", ((sent(2)["response"] as JsonObject)["response"] as JsonObject)["behavior"].textOrNull())

        val out = fake("""echo '{"type":"assistant","error":"authentication_failed","message":{"content":[{"type":"text","text":"Not logged in"}]}}'; echo '{"type":"result","subtype":"success","is_error":true,"result":"Not logged in"}'""")
            .turn(CliTurn("x", dir, { AgentMode.ASK }), seen)
        assertTrue(out.needsSignIn && out.error == "Not logged in" && seen.log.none { "logged in" in it })

        val crash = fake("echo 'cannot execute' >&2; exit 126").turn(CliTurn("x", dir, { AgentMode.ASK }), seen)
        assertEquals("cannot execute", crash.error)
    }

    @Test
    fun stoppingEndsTheProgramAndWhatItStarted() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val seen = Seen().apply { onApprove = { waiting.complete(Unit); CompletableDeferred<Unit>().await() } }
        val job = launch(Dispatchers.Default) {
            fake("""trap '' TERM; sleep 987 & echo '{"type":"control_request","request_id":"r","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{}}}'; wait; wait""")
                .turn(CliTurn("x", dir, { AgentMode.ASK }), seen)
        }
        withTimeout(5_000) { waiting.await() }
        withTimeout(8_000) { job.cancelAndJoin() }
        delay(200)
        val left = ProcessBuilder("sh", "-c", "ps -eo args | grep -x 'sleep 987' || true").start().inputStream.bufferedReader().readText()
        assertEquals("", left)
    }

    /** With KODRIX_CLAUDE="<command that starts Claude Code>": the real program, with a stand-in for the API and no account. */
    @Test
    fun theRealProgram() = runBlocking {
        val command = System.getenv("KODRIX_CLAUDE")?.split(" ") ?: return@runBlocking
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            val body = x.requestBody.bufferedReader().readText()
            fun event(json: String) = "event: ${Regex("\"type\":\"(\\w+)\"").find(json)!!.groupValues[1]}\ndata: $json\n\n"
            val turnTwo = "\"tool_result\"" in body
            val block = if (turnTwo) """{"type":"text","text":""}""" else """{"type":"tool_use","id":"t1","name":"Write","input":{}}"""
            val delta = if (turnTwo) """{"type":"text_delta","text":"All done"}""" else """{"type":"input_json_delta","partial_json":"{\"file_path\":\"$dir/made.txt\",\"content\":\"hello\"}"}"""
            val out = (event("""{"type":"message_start","message":{"id":"m","type":"message","role":"assistant","model":"x","content":[],"stop_reason":null,"usage":{"input_tokens":1,"output_tokens":1}}}""") +
                event("""{"type":"content_block_start","index":0,"content_block":$block}""") + event("""{"type":"content_block_delta","index":0,"delta":$delta}""") +
                event("""{"type":"content_block_stop","index":0}""") +
                event("""{"type":"message_delta","delta":{"stop_reason":"${if (turnTwo) "end_turn" else "tool_use"}"},"usage":{"output_tokens":5}}""") + event("""{"type":"message_stop"}""")).toByteArray()
            x.responseHeaders.add("content-type", "text/event-stream")
            x.sendResponseHeaders(200, 0)
            x.responseBody.use { it.write(out) }
        }
        server.start()
        val home = Files.createTempDirectory("home").toFile()
        val claude = ClaudeCode { args, folder ->
            ProcessBuilder(command + args).directory(folder).apply {
                environment().keys.filter { it.startsWith("CLAUDE") || it.startsWith("ANTHROPIC") }.forEach { environment().remove(it) }
                environment().putAll(mapOf("HOME" to home.path, "ANTHROPIC_BASE_URL" to "http://127.0.0.1:${server.address.port}", "ANTHROPIC_API_KEY" to "none", "DISABLE_AUTOUPDATER" to "1", "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC" to "1"))
            }
        }
        val seen = Seen()
        val first = withTimeout(60_000) { claude.turn(CliTurn("make a file", dir, { AgentMode.ASK }), seen) }
        assertEquals(null, first.error)
        assertEquals("hello", File(dir, "made.txt").readText())
        assertTrue("before made.txt false" in seen.log && "approve write_file made.txt" in seen.log && "text All done" in seen.log, seen.log.toString())
        val again = withTimeout(60_000) { claude.turn(CliTurn("thanks", dir, { AgentMode.ASK }, conversation = first.conversation), seen) }
        assertEquals(first.conversation, again.conversation)
        server.stop(0)
    }
}
