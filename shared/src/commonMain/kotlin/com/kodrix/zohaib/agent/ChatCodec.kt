package com.kodrix.zohaib.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal val agentJson = Json { ignoreUnknownKeys = true; isLenient = true }

internal fun JsonElement?.textOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

/** Collects one streamed answer, line by line. */
interface AnswerReader {
    /** The provider said that this was all. */
    val done: Boolean
    /** Enough came to use the answer, also when the connection ended without a goodbye. */
    val complete: Boolean
    val isEmpty: Boolean
    fun line(raw: String)
    fun result(): ChatResponse
}

/** The OpenAI chat format, which most services speak. Turns the conversation into a request body, and a streamed answer back into a [ChatResponse]. */
object ChatCodec {
    fun request(
        model: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
        /** Ask for the token counts at the end of the stream. A few servers don't know this field. */
        countTokens: Boolean = true,
        /** Mark what can be reused, for services that pass Anthropic's cache marks on. The others cache by themselves. */
        cacheMarks: Boolean = false,
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("stream", true)
        if (countTokens) put("stream_options", buildJsonObject { put("include_usage", true) })
        put("messages", buildJsonArray { messages.forEachIndexed { i, m -> add(message(m, cacheMarks && (i == 0 || i == messages.lastIndex))) } })
        if (tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                tools.forEach { t ->
                    add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", t.name)
                            put("description", t.description)
                            put("parameters", t.parameters)
                        })
                    })
                }
            })
            put("tool_choice", "auto")
        }
    }

    private fun message(m: ChatMessage, cache: Boolean): JsonObject = buildJsonObject {
        put("role", m.role)
        put("content", if (cache && !m.content.isNullOrEmpty()) buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", m.content); put("cache_control", buildJsonObject { put("type", "ephemeral") }) })
        } else m.content?.let { JsonPrimitive(it) } ?: JsonNull)
        m.toolCallId?.let { put("tool_call_id", it) }
        m.name?.let { put("name", it) }
        if (m.toolCalls.isNotEmpty()) {
            put("tool_calls", buildJsonArray {
                m.toolCalls.forEach { c ->
                    add(buildJsonObject {
                        put("id", c.id)
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", c.name)
                            put("arguments", c.arguments)
                        })
                        c.extra?.let { put("extra_content", it) }
                    })
                }
            })
        }
    }

    /** Collects the `data:` lines of one streamed answer. */
    class StreamReader(private val onText: (String) -> Unit = {}) : AnswerReader {
        private class Partial(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder(), var extra: JsonObject? = null)

        private val text = StringBuilder()
        private val calls = sortedMapOf<Int, Partial>()
        private var finish: String? = null
        private var usage: TokenUse? = null
        override var done = false
            private set

        override fun line(raw: String) {
            if (!raw.startsWith("data:")) return
            val payload = raw.removePrefix("data:").trim()
            if (payload.isEmpty()) return
            if (payload == "[DONE]") { done = true; return }
            val obj = try {
                agentJson.parseToJsonElement(payload) as? JsonObject ?: return
            } catch (_: Exception) {
                return
            }
            if (obj["error"].let { it != null && it !is JsonNull }) throw errorFrom(0, obj)
            (obj["usage"] as? JsonObject)?.let { u ->
                fun n(o: JsonObject?, name: String) = o?.get(name).textOrNull()?.toLongOrNull()
                usage = TokenUse(
                    n(u, "prompt_tokens") ?: 0,
                    n(u["prompt_tokens_details"] as? JsonObject, "cached_tokens") ?: n(u, "prompt_cache_hit_tokens") ?: 0,
                    n(u, "completion_tokens") ?: 0,
                )
            }
            val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
            choice["finish_reason"].textOrNull()?.let { finish = it }
            val delta = choice["delta"] as? JsonObject ?: return
            delta["content"].textOrNull()?.takeIf { it.isNotEmpty() }?.let { text.append(it); onText(it) }
            (delta["tool_calls"] as? JsonArray)?.forEach { el ->
                val o = el as? JsonObject ?: return@forEach
                val id = o["id"].textOrNull().orEmpty()
                // Some servers leave the index out: a new id then means a new call.
                val index = (o["index"] as? JsonPrimitive)?.intOrNull
                    ?: calls.entries.firstOrNull { id.isNotEmpty() && it.value.id == id }?.key
                    ?: if (id.isNotEmpty() || calls.isEmpty()) calls.size else calls.lastKey()
                val p = calls.getOrPut(index) { Partial() }
                if (id.isNotEmpty()) p.id = id
                val fn = o["function"] as? JsonObject
                fn?.get("name").textOrNull()?.takeIf { it.isNotEmpty() }?.let { p.name = it }
                fn?.get("arguments")?.let { a -> p.args.append(a.textOrNull() ?: if (a is JsonObject) a.toString() else "") }
                (o["extra_content"] as? JsonObject)?.let { p.extra = it }
            }
        }

        override fun result(): ChatResponse = ChatResponse(
            content = text.toString().ifEmpty { null },
            toolCalls = calls.entries.filter { it.value.name.isNotEmpty() }.map { (i, p) ->
                ToolCall(p.id.ifEmpty { "call_$i" }, p.name, p.args.toString().ifBlank { "{}" }, p.extra)
            },
            finishReason = finish,
            usage = usage,
        )

        /** Nothing at all came back: the connection was cut, or the server spoke another format. */
        override val isEmpty: Boolean get() = text.isEmpty() && calls.isEmpty() && finish == null
        // Some servers close the stream after the last piece without saying [DONE].
        override val complete: Boolean get() = done || finish != null
    }

    /** The readable part of an error body: `{error: "..."}`, `{error: {message: "..."}}` or plain text. */
    fun errorFrom(httpStatus: Int, body: JsonElement): ModelException {
        val inner = (body as? JsonObject)?.get("error") ?: body
        val msg = inner.textOrNull() ?: (inner as? JsonObject)?.get("message").textOrNull() ?: inner.toString()
        val status = ((body as? JsonObject)?.get("status") as? JsonPrimitive)?.intOrNull
            ?: ((inner as? JsonObject)?.get("status") as? JsonPrimitive)?.intOrNull
            ?: ((inner as? JsonObject)?.get("code") as? JsonPrimitive)?.intOrNull
            ?: httpStatus
        return ModelException(status, msg.take(600))
    }

    fun errorFrom(httpStatus: Int, body: String): ModelException {
        val parsed = try { agentJson.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null }
        return if (parsed != null) errorFrom(httpStatus, parsed)
        else ModelException(httpStatus, body.ifBlank { "The provider answered $httpStatus" }.take(600))
    }
}
