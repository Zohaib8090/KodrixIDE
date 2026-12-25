package com.kodrix.zohaib.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** One message of the conversation, in a shape that every provider's format can be made from. */
data class ChatMessage(
    val role: String,
    val content: String? = null,
    val toolCallId: String? = null,
    val name: String? = null,
    val toolCalls: List<ToolCall> = emptyList(),
    /**
     * Anthropic's answer exactly as it came, with its signed thinking. It has to go back unchanged, and only
     * while nothing before it has changed; without it the plain fields above are sent.
     */
    val raw: JsonArray? = null,
)

data class ToolCall(
    val id: String,
    val name: String,
    /** JSON text, exactly as the model wrote it. */
    val arguments: String,
    /** Provider data that has to be sent back with the call (Gemini's thought signature). */
    val extra: JsonObject? = null,
)

data class ToolDefinition(
    val name: String,
    val description: String,
    val parameters: JsonObject,
)

data class ChatResponse(
    val content: String?,
    val toolCalls: List<ToolCall>,
    val finishReason: String?,
    val usage: TokenUse? = null,
    val raw: JsonArray? = null,
)

data class ProviderInfo(
    val id: String,
    val label: String,
    val protocol: String,
    val models: List<String>,
    val enabled: Boolean,
    val supportsReasoning: Boolean,
    /** The user may type a model name that isn't in [models]. */
    val anyModel: Boolean = false,
)

/** Something that can answer a conversation. The app uses [ProviderClient]; tests use a scripted one. */
interface ModelClient {
    /** How many tokens the model can take, when its provider says so. */
    fun window(provider: String, model: String): Int? = null

    suspend fun chat(
        provider: String,
        model: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
        onText: (String) -> Unit,
    ): ChatResponse
}

/** A failed model request. [status] is the provider's HTTP status when there was one, else 0. */
class ModelException(val status: Int, message: String) : Exception(message) {
    val isTemporary: Boolean
        get() = status == 0 || status == 408 || status == 409 || status == 429 || status == 529 || status in 500..504

    /** Signed thinking was refused, because something before it is no longer what it was. */
    val isAboutThinking: Boolean get() = status == 400 && "thinking" in message.orEmpty().lowercase()

    val isContextFull: Boolean
        get() {
            val m = message.orEmpty().lowercase()
            return status == 413 || listOf(
                "context length", "context_length", "context window", "maximum context", "prompt is too long",
                "too many tokens", "input token count",
            ).any { it in m }
        }
}
