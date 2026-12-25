package com.kodrix.zohaib.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Anthropic's Messages format. */
object AnthropicCodec {
    /** Room for a whole file in one call, and for thinking. The answer is streamed, so a high limit costs nothing. */
    private const val MAX_TOKENS = 32_000
    private val CACHE = buildJsonObject { put("type", "ephemeral") }

    fun request(model: String, messages: List<ChatMessage>, tools: List<ToolDefinition>): JsonObject = buildJsonObject {
        put("model", model)
        put("max_tokens", MAX_TOKENS)
        put("stream", true)
        val system = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content.orEmpty() }
        // Two marks: one after the tools and instructions, one after the chat so far. The next step then
        // pays about a tenth for everything before it.
        if (system.isNotEmpty()) put("system", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", system); put("cache_control", CACHE) }) })
        if (tools.isNotEmpty()) put("tools", buildJsonArray {
            tools.forEach { t -> add(buildJsonObject { put("name", t.name); put("description", t.description); put("input_schema", t.parameters) }) }
        })
        put("messages", conversation(messages.filter { it.role != "system" }))
    }

    private fun conversation(messages: List<ChatMessage>): JsonArray {
        // Neighbours of one role are joined: the results of parallel calls belong in one user message.
        val turns = mutableListOf<Pair<String, MutableList<JsonElement>>>()
        fun add(role: String, blocks: List<JsonElement>) {
            if (blocks.isEmpty()) return
            if (turns.lastOrNull()?.first == role) turns.last().second.addAll(blocks) else turns.add(role to blocks.toMutableList())
        }
        for (m in messages) {
            val text = m.content?.takeIf { it.isNotBlank() }?.let { listOf(buildJsonObject { put("type", "text"); put("text", it) }) }.orEmpty()
            when (m.role) {
                "tool" -> add("user", listOf(buildJsonObject {
                    put("type", "tool_result"); put("tool_use_id", m.toolCallId.orEmpty()); put("content", m.content?.ifEmpty { null } ?: "(no output)")
                }))
                "assistant" -> add("assistant", m.raw ?: (text + m.toolCalls.map { c ->
                    buildJsonObject {
                        put("type", "tool_use"); put("id", c.id); put("name", c.name)
                        // Cut-off arguments can't be sent; the result already says what went wrong.
                        put("input", try { agentJson.parseToJsonElement(c.arguments) as? JsonObject } catch (_: Exception) { null } ?: JsonObject(emptyMap()))
                    }
                }))
                else -> add("user", text)
            }
        }
        // Thinking can't carry the mark, and it never ends a turn that is followed by a request.
        (turns.lastOrNull()?.second)?.let { blocks -> blocks[blocks.lastIndex] = JsonObject(blocks.last() as JsonObject + ("cache_control" to CACHE)) }
        return buildJsonArray { turns.forEach { (role, blocks) -> add(buildJsonObject { put("role", role); put("content", JsonArray(blocks)) }) } }
    }

    class StreamReader(private val onText: (String) -> Unit = {}) : AnswerReader {
        private class Block(val start: JsonObject) {
            val text = StringBuilder(); val json = StringBuilder(); val thinking = StringBuilder(); var signature = ""
            val type get() = start["type"].textOrNull().orEmpty()
        }

        private val blocks = sortedMapOf<Int, Block>()
        private var stop: String? = null
        private var usage = TokenUse()
        override var done = false
            private set
        override val complete get() = done
        override val isEmpty get() = blocks.isEmpty() && stop == null

        override fun line(raw: String) {
            if (!raw.startsWith("data:")) return
            val e = try { agentJson.parseToJsonElement(raw.removePrefix("data:").trim()) as? JsonObject } catch (_: Exception) { null } ?: return
            val index = e["index"].textOrNull()?.toIntOrNull() ?: 0
            when (e["type"].textOrNull()) {
                "message_start" -> count((e["message"] as? JsonObject)?.get("usage") as? JsonObject)
                "content_block_start" -> (e["content_block"] as? JsonObject)?.let { b ->
                    blocks[index] = Block(b)
                    b["text"].textOrNull()?.takeIf { it.isNotEmpty() }?.let { blocks[index]!!.text.append(it); onText(it) }
                }
                "content_block_delta" -> {
                    val b = blocks[index] ?: return
                    val d = e["delta"] as? JsonObject ?: return
                    d["text"].textOrNull()?.let { b.text.append(it); onText(it) }
                    d["partial_json"].textOrNull()?.let { b.json.append(it) }
                    d["thinking"].textOrNull()?.let { b.thinking.append(it) }
                    d["signature"].textOrNull()?.let { b.signature += it }
                }
                "message_delta" -> {
                    (e["delta"] as? JsonObject)?.get("stop_reason").textOrNull()?.let { stop = it }
                    count(e["usage"] as? JsonObject)
                }
                "message_stop" -> done = true
                "error" -> throw ChatCodec.errorFrom(if ((e["error"] as? JsonObject)?.get("type").textOrNull() == "overloaded_error") 529 else 0, e)
            }
        }

        private fun count(u: JsonObject?) {
            fun n(name: String) = u?.get(name).textOrNull()?.toLongOrNull()
            val cached = n("cache_read_input_tokens")
            val input = n("input_tokens")
            if (input != null) usage = usage.copy(input = input + (cached ?: 0) + (n("cache_creation_input_tokens") ?: 0), cached = cached ?: 0)
            n("output_tokens")?.let { usage = usage.copy(output = it) }
        }

        override fun result(): ChatResponse {
            if (stop == "refusal") throw ModelException(400, "The model declined this request. Try another model or word it differently.")
            val all = blocks.values
            return ChatResponse(
                content = all.filter { it.type == "text" }.joinToString("") { it.text }.ifEmpty { null },
                toolCalls = all.filter { it.type == "tool_use" }.map { ToolCall(it.start["id"].textOrNull().orEmpty(), it.start["name"].textOrNull().orEmpty(), it.json.toString().ifBlank { "{}" }) },
                finishReason = when (stop) { "tool_use" -> "tool_calls"; "max_tokens" -> "length"; else -> "stop" },
                usage = usage,
                raw = raw(),
            )
        }

        /** The answer as it has to go back; null when nothing in it is signed or a call was cut off. */
        private fun raw(): JsonArray? {
            if (stop == "max_tokens" || blocks.values.none { "thinking" in it.type }) return null
            return buildJsonArray {
                for (b in blocks.values) when (b.type) {
                    "text" -> if (b.text.isNotBlank()) add(JsonObject(b.start + ("text" to JsonPrimitive(b.text.toString()))))
                    "thinking" -> add(JsonObject(b.start + ("thinking" to JsonPrimitive(b.thinking.toString())) + ("signature" to JsonPrimitive(b.signature))))
                    "tool_use" -> add(JsonObject(b.start + ("input" to (try { agentJson.parseToJsonElement(b.json.toString().ifBlank { "{}" }) } catch (_: Exception) { return null }))))
                    else -> add(b.start)
                }
            }
        }
    }
}
