package com.kodrix.zohaib.agent

import kotlinx.serialization.json.JsonObject

/** One message of the conversation, in the OpenAI chat shape the local agent server speaks. */
data class ChatMessage(
    val role: String,
    val content: String? = null,
    val toolCallId: String? = null,
    val name: String? = null,
    val toolCalls: List<ToolCall> = emptyList(),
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

/** Something that can answer a conversation. The app uses [AiHttpClient]; tests use a scripted one. */
interface ModelClient {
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

    val isContextFull: Boolean
        get() {
            val m = message.orEmpty().lowercase()
            return status == 413 || listOf(
                "context length", "context_length", "context window", "maximum context", "prompt is too long",
                "too many tokens", "input token count",
            ).any { it in m }
        }
}
