package com.kodrix.zohaib.agent

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AgentLoopTest {
    private fun result(m: List<ChatMessage>) = m.last { it.role == "tool" }.content.orEmpty()

    @Test
    fun modelSeesItsToolResults() = runBlocking {
        val p = TestProject()
        p.put("a.txt", "the secret word is plum")
        val model = ScriptedModel(
            { calls(call("read_file", "path" to "a.txt")) },
            { m -> says(result(m)) },
        )
        assertEquals(AgentLoop.End.DONE, p.loop(model).run("what is in a.txt?"))
        assertTrue("plum" in p.history.last().content!!)
    }

    @Test
    fun everyCallOfOneAnswerIsJudgedAndAnswered() = runBlocking {
        val p = TestProject()
        p.put("a.txt", "x")
        p.approve = { false }
        val model = ScriptedModel(
            { calls(call("read_file", "path" to "a.txt"), call("run_command", "command" to "rm -rf a.txt"), call("list_files")) },
            { m ->
                assertEquals(3, m.count { it.role == "tool" })
                says("ok")
            },
        )
        p.loop(model).run("go")
        assertEquals(listOf("run_command: rm -rf a.txt"), p.asked)
        assertTrue(File(p.dir, "a.txt").exists(), "a refused command must not run")
    }

    @Test
    fun workGoesOnAfterAnApproval() = runBlocking {
        val p = TestProject()
        p.put("old.txt", "x")
        p.approve = { true }
        val model = ScriptedModel(
            { calls(call("delete_file", "path" to "old.txt")) },
            { calls(call("write_file", "path" to "new.txt", "content" to "1")) },
            { calls(call("run_command", "command" to "cat new.txt")) },
            { says("done") },
        )
        p.loop(model).run("go")
        assertFalse(File(p.dir, "old.txt").exists())
        assertEquals("1", p.contentOf("new.txt"))
    }

    @Test
    fun stopKillsTheCommandAndKeepsTheHistoryValid() = runBlocking {
        val p = TestProject()
        p.mode = AgentMode.FULL
        val model = ScriptedModel(
            { calls(call("run_command", "command" to "sleep 61 & sleep 62"), call("list_files")) },
            { says("resumed") },
        )
        val job = launch { p.loop(model).run("go") }
        delay(700)
        job.cancelAndJoin()
        ScriptedModel.checkValid(p.history)
        val left = ProcessBuilder("sh", "-c", "ps -eo args | grep -cE '^sleep 6[12]$'").start().inputStream.bufferedReader().readText().trim()
        assertEquals("0", left, "processes left behind")
        p.loop(model).run("go on")
        assertEquals("resumed", p.history.last().content)
    }

    @Test
    fun remindsOnceToCheckChangedCode() = runBlocking {
        val p = TestProject().apply { approve = { true } }
        p.put("main.py", "print(1)\n")
        val model = ScriptedModel(
            { calls(call("read_file", "path" to "main.py")) },
            { calls(call("edit_file", "path" to "main.py", "old_string" to "1", "new_string" to "2")) },
            { says("All done") },
            { m -> assertTrue("ran nothing" in m.last().content!!); calls(call("run_command", "command" to "python3 main.py")) },
            { m -> assertTrue(result(m).startsWith("2")); says("checked") },
        )
        p.loop(model).run("print 2")
        assertEquals("checked", p.history.last().content)
    }

    @Test
    fun badCallsComeBackAsErrors() = runBlocking {
        val p = TestProject()
        val model = ScriptedModel(
            { calls(ToolCall("x", "read_file", "{\"path\": "), call("fly"), call("read_file")) },
            { m ->
                val r = m.filter { it.role == "tool" }.map { it.content!! }
                assertTrue("not valid JSON" in r[0]); assertTrue("no tool named fly" in r[1]); assertTrue("Missing argument: path" in r[2])
                says("ok")
            },
        )
        p.loop(model).run("go")
        Unit
    }

    @Test
    fun temporaryErrorsAreTriedAgainAndOthersAreNot() = runBlocking {
        val p = TestProject()
        var n = 0
        val busy = ScriptedModel({ throw ModelException(529, "overloaded") }, { throw ModelException(429, "slow down") }, { n++; says("ok") })
        p.loop(busy).run("hi")
        assertEquals(1, n)
        assertEquals(2, p.notices.size)
        val denied = ScriptedModel({ throw ModelException(401, "bad key") })
        assertFailsWith<ModelException> { p.loop(denied).run("hi") }
        assertEquals(1, denied.requests.size)
    }

    @Test
    fun stopsWhenTheSameCallKeepsFailing() = runBlocking {
        val p = TestProject()
        val same = { _: List<ChatMessage> -> calls(call("read_file", "path" to "nope.txt")) }
        assertEquals(AgentLoop.End.STUCK, p.loop(ScriptedModel(*Array(20) { same })).run("go"))
        assertEquals(RepeatWatch.STOP, p.history.count { it.role == "tool" })
    }

    @Test
    fun longChatsAreSummarizedWithoutLosingAResult() = runBlocking {
        val p = TestProject()
        p.put("big.txt", (1..400).joinToString("\n") { "line $it of a fairly long file with some text in it" })
        var summaries = 0
        val client = object : ModelClient {
            var step = 0
            override suspend fun chat(provider: String, model: String, messages: List<ChatMessage>, tools: List<ToolDefinition>, onText: (String) -> Unit): ChatResponse {
                ScriptedModel.checkValid(messages)
                if (tools.isEmpty()) { summaries++; return says("SUMMARY: the user wants big.txt read") }
                assertTrue(AgentContext.tokens(messages) < 16_000, "over the window")
                return if (++step <= 14) calls(call("read_file", "path" to "big.txt", "offset" to step)) else says("finished")
            }
        }
        p.loop(client, window = 16_000).run("read big.txt many times")
        assertTrue(summaries > 0)
        assertTrue(p.history.first().content!!.contains("SUMMARY"))
        assertEquals("finished", p.history.last().content)
    }

    @Test
    fun aFullContextIsMadeSmallerOnce() = runBlocking {
        val p = TestProject()
        repeat(20) { p.history.add(ChatMessage("user", "q$it " + "x".repeat(8000))); p.history.add(ChatMessage("assistant", "a$it")) }
        val model = ScriptedModel({ throw ModelException(400, "maximum context length is 8192") }, { says("sum") }, { says("ok") })
        p.loop(model).run("next")
        assertEquals("ok", p.history.last().content)
    }

    @Test
    fun questionsReachTheUser() = runBlocking {
        val p = TestProject()
        val c = ToolCall("q", "ask_user", """{"question":"Which?","options":["Blue","Red"]}""")
        val model = ScriptedModel({ calls(c) }, { m -> says(result(m)) })
        p.loop(model).run("paint it")
        assertTrue("Blue" in p.history.last().content!!)
    }
}
