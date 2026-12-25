package com.kodrix.zohaib.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AutoAgentTest {
    private suspend fun until(what: () -> Boolean) = withTimeout(8_000) { while (!what()) delay(10) }

    /** Projects in a temporary folder, and an agent that can be started again as after an app restart. */
    private class Rig(vararg projects: String) : AgentHost {
        val root: File = Files.createTempDirectory("kodrix-host").toFile().canonicalFile
        override val scope = CoroutineScope(Dispatchers.Default)
        override val scratch = File(root, "scratch")
        var program: CliAgent? = null
        override val app = object : KodrixApp {
            override fun environment() = "java 21"
            override fun projectNames() = File(root, "projects").list()!!.sorted()
            override suspend fun packages(action: String, name: String, version: String, onOutput: (String) -> Unit) = "$action $name done"
            override suspend fun checkPage(url: String) = "title: x"
            override suspend fun openPreview(url: String) = "shown"
            override suspend fun terminal() = "$ ls"
        }

        init { projects.forEach { File(root, "projects/$it").mkdirs() } }

        override fun open(project: String) = File(root, "projects/$project").takeIf { it.isDirectory }?.let(::make)
        override fun create(project: String) = make(File(root, "projects/$project").apply { mkdirs() })
        override fun cli(id: String) = program?.takeIf { it.id == id }
        private fun make(dir: File) = AgentProject(ProjectFiles(dir), CommandRunner { ProcessBuilder("/bin/sh", "-c", it).directory(dir) })
        fun file(path: String) = File(root, "projects/$path")

        fun agent(model: ModelClient, project: String = "one") = AutoAgent(
            model, { listOf(ProviderInfo("off", "Off", "openai", listOf("m"), false, false), ProviderInfo("test", "Test", "openai", listOf("m", "n"), true, false)) },
            SessionStore(File(root, "sessions")), this,
        ).also { a -> a.setProject(project); runBlocking { a.refreshProviders() } }
    }

    @Test
    fun aTaskFromMessageToUndo() = runBlocking {
        val r = Rig("one")
        val s = r.agent(ScriptedModel(
            { calls(ToolCall("p", "update_plan", """{"steps":[{"text":"Write it","state":"doing"}]}"""), call("write_file", "path" to "a.txt", "content" to "one\ntwo")) },
            { calls(call("run_command", "command" to "rm a.txt")) },
            { calls(call("run_command", "command" to "cat a.txt")) },
            { m -> assertTrue("refused" in m[m.size - 3].content!!); says("Finished") },
        )).current.value
        assertEquals("test", s.provider.value!!.id)
        assertEquals(AgentMode.ASK, s.mode.value, "a new session starts careful")
        s.setMode(AgentMode.EDIT)
        s.send("write a.txt")
        until { s.approval.value != null }
        assertEquals("rm a.txt", s.approval.value!!.summary)
        s.answer(s.approval.value!!, PendingApproval.Answer.NO)
        until { !s.running.value }
        assertEquals("Write it", s.plan.value.single().text)
        assertEquals("Finished", (s.items.value.last() as AgentItem.Answer).text)
        assertEquals(listOf(AgentItem.Step.State.OK, AgentItem.Step.State.FAILED, AgentItem.Step.State.OK), s.items.value.filterIsInstance<AgentItem.Step>().map { it.state })
        assertEquals("a.txt", s.changes.value.single().change.path)
        s.undoChanges()
        assertTrue(s.changes.value.isEmpty() && !r.file("one/a.txt").exists())
    }

    @Test
    fun stopWhileWaitingForAnApproval() = runBlocking {
        val s = Rig("one").agent(ScriptedModel({ calls(call("run_command", "command" to "npm install")) }, { says("fine") })).current.value
        s.send("install")
        until { s.approval.value != null }
        s.stop()
        until { !s.running.value }
        assertEquals(null, s.approval.value)
        s.send("go on")
        until { !s.running.value }
        assertEquals("fine", (s.items.value.last() as AgentItem.Answer).text)
    }

    @Test
    fun providerErrorsAreShown() = runBlocking {
        val s = Rig("one").agent(ScriptedModel({ throw ModelException(401, "Your key is wrong") })).current.value
        s.send("hi")
        until { !s.running.value }
        assertEquals("Your key is wrong", (s.items.value.last() as AgentItem.Notice).text)
    }

    @Test
    fun sessionsKeepTheirOwnChatAndModeAndSurviveARestart() = runBlocking {
        val r = Rig("one", "two")
        val a = r.agent(ScriptedModel({ says("first") }, { calls(call("write_file", "path" to "x.txt", "content" to "x")) }, { says("second") }))
        val s1 = a.current.value
        s1.setProvider(ActiveProvider("test", "n"))
        s1.send("Question one\nmore")
        until { !s1.running.value }
        a.newSession()
        val s2 = a.current.value
        assertTrue(s2.id != s1.id && s2.items.value.isEmpty())
        assertEquals("n", s2.provider.value!!.model, "the model used last")
        s2.setMode(AgentMode.FULL)
        s2.send("Make x")
        until { !s2.running.value }
        a.newSession()
        assertEquals(AgentMode.ASK, a.current.value.mode.value, "bypass stays in its own session")
        assertEquals(listOf("Make x", "Question one"), a.sessions.value.map { it.title })
        a.setProject("two")
        assertTrue(a.sessions.value.isEmpty() && a.current.value.project == "two")

        val later = r.agent(ScriptedModel({ m -> assertEquals(listOf("Make x", "second", "And now?"), m.filter { it.role != "tool" && it.role != "system" && it.toolCalls.isEmpty() }.map { it.content }); says("third") }))
        val again = later.current.value
        assertEquals(s2.id, again.id)
        assertEquals(AgentMode.FULL, again.mode.value)
        assertEquals("Make x", (again.items.value.first() as AgentItem.User).text)
        again.send("And now?")
        until { !again.running.value }
        assertEquals("third", (again.items.value.last() as AgentItem.Answer).text)
        assertEquals(again.items.value.size, again.items.value.map { it.id }.toSet().size)
        later.deleteSession(again.id)
        assertEquals(s1.id, later.current.value.id)
        assertEquals(listOf(s1.id), later.sessions.value.map { it.id })
    }

    @Test
    fun aSessionGoesOnWhileAnotherIsOnTheScreen() = runBlocking {
        val r = Rig("one")
        val a = r.agent(ScriptedModel({ calls(call("run_command", "command" to "echo hi > made.txt")) }, { says("done") }))
        val s1 = a.current.value
        s1.send("go")
        until { s1.approval.value != null }
        a.newSession()
        assertTrue(a.liveSession(s1.id) === s1)
        s1.answer(s1.approval.value!!, PendingApproval.Answer.YES)
        until { !s1.running.value }
        assertTrue(r.file("one/made.txt").exists())
        a.openSession(s1.id)
        assertEquals("done", (a.current.value.items.value.last() as AgentItem.Answer).text)
    }

    @Test
    fun anotherProjectAlwaysNeedsAYes() = runBlocking {
        val r = Rig("one", "two")
        r.file("two/lib.js").writeText("let a = 1\n")
        val a = r.agent(ScriptedModel(
            { calls(call("read_file", "path" to "lib.js", "project" to "two")) },
            { m -> assertTrue("isn't open" in m.last().content!!); calls(call("read_file", "path" to "../two/lib.js")) },
            { m -> assertTrue("outside the project" in m.last().content!!); calls(call("open_project", "name" to "two")) },
            { m -> assertTrue("lib.js" in m.last().content!!); calls(call("read_file", "path" to "lib.js", "project" to "two"), call("edit_file", "path" to "lib.js", "project" to "two", "old_string" to "1", "new_string" to "2")) },
            { m -> assertTrue("ALSO OPEN: two" !in m.first().content!!, "the instructions stay the same during one answer"); says("ok") },
        ))
        val s = a.current.value
        s.setMode(AgentMode.FULL)
        s.send("use two")
        until { s.approval.value != null }
        assertEquals("open_project", s.approval.value!!.tool)
        s.answer(s.approval.value!!, PendingApproval.Answer.YES)
        until { !s.running.value }
        assertEquals("ok", (s.items.value.last() as? AgentItem.Answer)?.text, s.items.value.last().toString())
        assertEquals("let a = 2\n", r.file("two/lib.js").readText())
        assertEquals("two", s.changes.value.single().project)
        assertEquals(listOf("two"), r.agent(ScriptedModel()).current.value.otherProjects, "the yes holds for this session after a restart")
    }

    @Test
    fun aPlainChatWithoutAProject() = runBlocking {
        val r = Rig("one")
        val s = r.agent(ScriptedModel({ m -> assertTrue("No project is open" in m.first().content!!); calls(call("list_files")) }, { m -> assertTrue("open_project" in m.last().content!!); says("A closure is a function.") }), "").current.value
        s.send("what is a closure")
        until { !s.running.value }
        assertEquals("A closure is a function.", (s.items.value.last() as AgentItem.Answer).text)
    }

    @Test
    fun aVendorsProgramAnswersInTheSameScreen() = runBlocking {
        val r = Rig("one")
        val seen = mutableListOf<CliTurn>()
        r.program = object : CliAgent {
            override val id = "claude-code"
            override val label = "Claude Code"
            override suspend fun turn(turn: CliTurn, events: CliEvents): CliResult {
                seen.add(turn)
                if (seen.size == 1) return CliResult(null, "Not logged in", needsSignIn = true)
                val f = File(turn.folder, "b.txt")
                events.toolStarted("t", "write_file", "b.txt")
                check(events.approve("write_file", "b.txt", "it changes a file", kotlinx.serialization.json.JsonObject(emptyMap()), false) == CliAnswer.YES)
                events.beforeEdit(f); f.writeText("b"); events.toolFinished("t", true, "ok"); events.text("Made it")
                return CliResult("conv", usage = TokenUse(10, 8, 2))
            }
        }
        val a = r.agent(ScriptedModel({ says("hello") }, { m -> assertTrue(m.any { it.content == "Made it" }); says("yes") }))
        val s = a.current.value
        s.send("hi"); until { !s.running.value }
        s.setProvider(ActiveProvider("claude-code", ""))
        s.send("make b"); until { !s.running.value }
        assertTrue(s.needsSignIn.value)
        s.send("make b"); until { s.approval.value != null }
        s.answer(s.approval.value!!, PendingApproval.Answer.YES); until { !s.running.value }
        assertTrue("hello" in seen[1].text && seen[1].conversation == null && "java 21" in seen[1].notes)
        assertEquals("b.txt", s.changes.value.single().change.path)
        assertEquals(TokenUse(10, 8, 2), s.usage.value)
        s.send("more"); until { s.approval.value != null }
        s.answer(s.approval.value!!, PendingApproval.Answer.YES); until { !s.running.value }
        assertEquals("conv" to "more", seen[2].conversation to seen[2].text)
        s.setProvider(ActiveProvider("test", "m"))
        s.send("did it work?"); until { !s.running.value }
        assertEquals("yes", (s.items.value.last() as AgentItem.Answer).text)
    }

    @Test
    fun appFunctionsAskOnlyWhenTheyChangeSomething() {
        fun d(mode: AgentMode, tool: String, vararg args: Pair<String, Any>) = AgentPolicy().decide(
            mode, StandardTools.all.first { it.name == tool }, agentJson.parseToJsonElement(call(tool, *args).arguments) as kotlinx.serialization.json.JsonObject)
        assertEquals(Decision.Allow, d(AgentMode.ASK, "packages", "action" to "search", "name" to "java"))
        assertTrue(d(AgentMode.EDIT, "packages", "action" to "install", "name" to "java") is Decision.Ask)
        assertEquals(Decision.Allow, d(AgentMode.FULL, "packages", "action" to "install", "name" to "java"))
        assertEquals(Decision.Allow, d(AgentMode.ASK, "check_page", "url" to "http://localhost:3000/a?b"))
        for (u in listOf("https://evil.com", "http://localhost.evil.com", "http://localhost@evil.com/", "http://localhost:80@evil.com")) assertTrue(d(AgentMode.EDIT, "check_page", "url" to u) is Decision.Ask, u)
        assertTrue(d(AgentMode.FULL, "open_project", "name" to "x") is Decision.Ask)
    }

    @Test
    fun aChatCutOffDuringAStepIsStillValid() {
        val c = ToolCall("1", "read_file", "{}"); val d = ToolCall("2", "read_file", "{}")
        val fixed = SessionStore.complete(listOf(ChatMessage("user", "a"), ChatMessage("assistant", null, toolCalls = listOf(c, d)), ChatMessage("tool", "x", "1")))
        ScriptedModel.checkValid(fixed)
        assertEquals(4, fixed.size)
        assertEquals(fixed, SessionStore.complete(fixed))
    }
}
