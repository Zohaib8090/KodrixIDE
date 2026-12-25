package com.kodrix.zohaib.agent

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Checks the jobs themselves: each fails when nothing is done and passes with its known answer. */
class AgentJobsTest {
    @Test
    fun jobsFailUntouchedAndPassWithTheKnownAnswer() = runBlocking {
        for (job in agentJobs) {
            val idle = runJob(job, ScriptedModel({ says("done") }), "t", "t")
            assertFalse(idle.passed, "${job.name} passes without any work")
            val steps = job.solution.map { c -> { _: List<ChatMessage> -> calls(c) } }
            val done = List(2) { { _: List<ChatMessage> -> says("done") } }
            val r = runJob(job, ScriptedModel(*(steps + done).toTypedArray()), "t", "t")
            assertTrue(r.passed, "${job.name}: ${r.why}")
        }
    }
}
