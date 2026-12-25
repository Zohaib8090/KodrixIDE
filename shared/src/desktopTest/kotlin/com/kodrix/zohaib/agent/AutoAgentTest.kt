package com.kodrix.zohaib.agent

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AutoAgentTest {
    private suspend fun until(what: () -> Boolean) = withTimeout(8_000) { while (!what()) delay(10) }

    private fun agent(p: TestProject, model: ModelClient) = AutoAgent(
        model, { listOf(ProviderInfo("off", "Off", "openai", listOf("m"), false, false), ProviderInfo("test", "Test", "openai", listOf("m"), true, false)) }, CoroutineScope(Dispatchers.Default),
    ).also { it.setProject(AgentProject(p.files, p.commands)) }

    @Test
    fun aTaskFromMessageToUndo() = runBlocking {
        val p = TestProject()
        val a = agent(p, ScriptedModel(
            { calls(ToolCall("p", "update_plan", """{"steps":[{"text":"Write it","state":"doing"}]}"""), call("write_file", "path" to "a.txt", "content" to "one\ntwo")) },
            { calls(call("run_command", "command" to "rm a.txt")) },
            { calls(call("run_command", "command" to "cat a.txt")) },
            { m -> assertTrue("refused" in m[m.size - 3].content!!); says("Finished") },
        ))
        assertTrue(a.refreshProviders())
        assertEquals("test", a.active.value!!.id)
        a.send("write a.txt")
        until { a.approval.value != null }
        assertEquals("rm a.txt", a.approval.value!!.summary)
        a.answer(a.approval.value!!, PendingApproval.Answer.NO)
        until { !a.running.value }
        assertEquals("Write it", a.plan.value.single().text)
        assertEquals("Finished", (a.items.value.last() as AgentItem.Answer).text)
        assertEquals(listOf(AgentItem.Step.State.OK, AgentItem.Step.State.FAILED, AgentItem.Step.State.OK), a.items.value.filterIsInstance<AgentItem.Step>().map { it.state })
        assertEquals("a.txt", a.changes.value.single().path)
        a.undoChanges()
        assertTrue(a.changes.value.isEmpty())
        assertTrue(!java.io.File(p.dir, "a.txt").exists())
    }

    @Test
    fun stopWhileWaitingForAnApproval() = runBlocking {
        val p = TestProject()
        val a = agent(p, ScriptedModel({ calls(call("run_command", "command" to "npm install")) }, { says("fine") }))
        a.refreshProviders()
        a.send("install")
        until { a.approval.value != null }
        a.stop()
        until { !a.running.value }
        assertEquals(null, a.approval.value)
        a.send("go on")
        until { !a.running.value }
        assertEquals("fine", (a.items.value.last() as AgentItem.Answer).text)
    }

    @Test
    fun providerErrorsAreShown() = runBlocking {
        val p = TestProject()
        val a = agent(p, ScriptedModel({ throw ModelException(401, "Your key is wrong") }))
        a.send("hi")
        assertTrue((a.items.value.last() as AgentItem.Notice).isError)
        a.refreshProviders()
        a.send("hi")
        until { !a.running.value }
        assertEquals("Your key is wrong", (a.items.value.last() as AgentItem.Notice).text)
    }
}
