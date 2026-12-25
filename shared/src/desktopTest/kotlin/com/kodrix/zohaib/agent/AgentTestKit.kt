package com.kodrix.zohaib.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files

/** Answers from a list of steps. Each step sees the conversation so far, as a real model would. */
class ScriptedModel(vararg steps: (List<ChatMessage>) -> ChatResponse) : ModelClient {
    private val steps = steps.toList()
    val requests = mutableListOf<List<ChatMessage>>()

    override suspend fun chat(provider: String, model: String, messages: List<ChatMessage>, tools: List<ToolDefinition>, onText: (String) -> Unit): ChatResponse {
        requests.add(messages.toList())
        checkValid(messages)
        val step = steps.getOrNull(requests.size - 1) ?: error("The script has only ${steps.size} steps; last message: ${messages.last()}")
        return step(messages).also { r -> r.content?.let(onText) }
    }

    companion object {
        /** What OpenAI, Anthropic and Gemini all insist on: each call is followed by its result, and each result has a call. */
        fun checkValid(messages: List<ChatMessage>) {
            var open = emptySet<String>()
            messages.forEachIndexed { i, m ->
                if (m.role == "tool") {
                    check(m.toolCallId in open) { "message $i is a result without a call" }
                    open = open - m.toolCallId!!
                } else {
                    check(open.isEmpty()) { "message $i comes before the results of $open" }
                    open = m.toolCalls.map { it.id }.toSet()
                }
            }
            check(open.isEmpty()) { "calls without a result: $open" }
        }
    }
}

private var callNumber = 0

fun call(name: String, vararg args: Pair<String, Any>): ToolCall =
    ToolCall("c${++callNumber}", name, JsonObject(args.associate { (k, v) -> k to if (v is Boolean) JsonPrimitive(v) else if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) }).toString())

fun calls(vararg c: ToolCall, text: String? = null) = ChatResponse(text, c.toList(), "tool_calls")
fun says(text: String) = ChatResponse(text, emptyList(), "stop")

class TestProject : AgentEvents {
    val dir: File = Files.createTempDirectory("kodrix-agent").toFile().canonicalFile
    val files = ProjectFiles(dir)
    val commands = CommandRunner { ProcessBuilder("/bin/sh", "-c", it).directory(dir) }
    val history = mutableListOf<ChatMessage>()
    val policy = AgentPolicy()
    var mode = AgentMode.EDIT
    var approve: (ToolCall) -> Boolean = { false }
    val asked = mutableListOf<String>()
    val notices = mutableListOf<String>()
    var plan = emptyList<PlanStep>()
    val project = AgentProject(files, commands)
    val context = ToolContext(project, { _, options -> options.first() }, { plan = it })

    fun put(path: String, text: String) = File(dir, path).run { parentFile.mkdirs(); writeText(text) }
    fun contentOf(path: String) = File(dir, path).readText()

    override suspend fun approve(call: ToolCall, tool: Tool, args: JsonObject, reason: String): Boolean {
        asked.add("${tool.name}: ${tool.summary(args)}")
        return approve(call)
    }

    override fun notice(text: String) { notices.add(text) }

    fun loop(model: ModelClient, window: Int = 128_000, maxSteps: Int = 50) =
        AgentLoop(model, "test", "test", StandardTools.all, policy, { mode }, context, this, history, maxSteps, window, retryDelayMs = 1)

    suspend fun tool(name: String, vararg args: Pair<String, Any>): String =
        StandardTools.all.first { it.name == name }.execute(agentJson.parseToJsonElement(call(name, *args).arguments) as JsonObject, context)
}
