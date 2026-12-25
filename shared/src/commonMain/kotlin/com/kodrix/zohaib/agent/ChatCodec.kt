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

/** Turns the conversation into a request body, and a streamed answer back into a [ChatResponse]. */
object ChatCodec {
    fun request(
        provider: String,
        model: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
        stream: Boolean,
    ): JsonObject = buildJsonObject {
        put("provider", provider)
        put("model", model)
        put("stream", stream)
        put("messages", buildJsonArray { messages.forEach { add(message(it)) } })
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

    private fun message(m: ChatMessage): JsonObject = buildJsonObject {
        put("role", m.role)
        put("content", m.content?.let { JsonPrimitive(it) } ?: JsonNull)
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
    class StreamReader(private val onText: (String) -> Unit = {}) {
        private class Partial(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder(), var extra: JsonObject? = null)

        private val text = StringBuilder()
        private val calls = sortedMapOf<Int, Partial>()
        private var finish: String? = null
        var done = false
            private set

        fun line(raw: String) {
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

        fun result(): ChatResponse = ChatResponse(
            content = text.toString().ifEmpty { null },
            toolCalls = calls.entries.filter { it.value.name.isNotEmpty() }.map { (i, p) ->
                ToolCall(p.id.ifEmpty { "call_$i" }, p.name, p.args.toString().ifBlank { "{}" }, p.extra)
            },
            finishReason = finish,
        )

        /** Nothing at all came back: the connection was cut, or the server spoke another format. */
        val isEmpty: Boolean get() = text.isEmpty() && calls.isEmpty() && finish == null
    }

    /** The readable part of an error body: `{error: "..."}`, `{error: {message: "..."}}` or plain text. */
    fun errorFrom(httpStatus: Int, body: JsonElement): ModelException {
        val inner = (body as? JsonObject)?.get("error") ?: body
        val msg = inner.textOrNull() ?: (inner as? JsonObject)?.get("message").textOrNull() ?: inner.toString()
        // The local server wraps the provider's answer; the provider's status is the one that matters.
        val status = ((body as? JsonObject)?.get("status") as? JsonPrimitive)?.intOrNull
            ?: ((inner as? JsonObject)?.get("status") as? JsonPrimitive)?.intOrNull
            ?: httpStatus
        return ModelException(status, msg.take(600))
    }

    fun errorFrom(httpStatus: Int, body: String): ModelException {
        val parsed = try { agentJson.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null }
        return if (parsed != null) errorFrom(httpStatus, parsed)
        else ModelException(httpStatus, body.ifBlank { "The agent server answered $httpStatus" }.take(600))
    }

    fun providers(body: String): List<ProviderInfo> {
        val list = (agentJson.parseToJsonElement(body) as? JsonObject)?.get("providers") as? JsonArray ?: return emptyList()
        return list.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["id"].textOrNull() ?: return@mapNotNull null
            ProviderInfo(
                id = id,
                label = o["label"].textOrNull() ?: id,
                protocol = o["protocol"].textOrNull().orEmpty(),
                models = (o["models"] as? JsonArray)?.mapNotNull { it.textOrNull() }.orEmpty(),
                enabled = o["enabled"].textOrNull() == "true",
                supportsReasoning = o["supportsReasoning"].textOrNull() == "true",
            )
        }
    }
}
