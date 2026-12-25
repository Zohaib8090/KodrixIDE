package com.kodrix.zohaib.agent

/**
 * Keeps a long conversation inside the model's window. The token estimate and the 85% mark come from
 * Zohara Agent's context.rs; there is no tokenizer, a token is taken as four characters.
 */
object AgentContext {
    const val COMPACT_AT = 0.85
    private const val KEEP_RESULTS = 8
    private const val SHORT_RESULT = 600

    fun tokens(text: String?): Int = ((text?.length ?: 0) + 3) / 4

    fun tokens(m: ChatMessage): Int = 6 + tokens(m.content) + m.toolCalls.sumOf { 8 + tokens(it.name) + tokens(it.arguments) }

    fun tokens(messages: List<ChatMessage>): Int = messages.sumOf { tokens(it) }

    fun tokensOf(tools: List<ToolDefinition>): Int = tools.sumOf { 8 + tokens(it.name) + tokens(it.description) + tokens(it.parameters.toString()) }

    fun windowFor(provider: String, model: String): Int {
        val m = model.lowercase()
        return when {
            provider.startsWith("ollama") -> 32_000
            "gemini" in m || "gpt-4.1" in m -> 1_000_000
            "claude" in m -> 200_000
            "deepseek" in m -> 64_000
            else -> 128_000
        }
    }

    /** Shortens old tool output, which is most of a coding chat. The latest results stay whole. */
    fun shortenOldResults(messages: List<ChatMessage>): List<ChatMessage> {
        val results = messages.indices.filter { messages[it].role == "tool" }
        val old = results.dropLast(KEEP_RESULTS).toSet()
        return messages.mapIndexed { i, m ->
            val text = m.content.orEmpty()
            if (i !in old || text.length <= SHORT_RESULT) m
            else m.copy(content = text.take(SHORT_RESULT / 2) + "\n[older output shortened; run the tool again if you need it]\n" + text.takeLast(SHORT_RESULT / 2))
        }
    }

    /**
     * Where the recent part starts when the rest is summarized. It never starts at a tool result: a
     * result without its call makes every provider refuse the request.
     */
    fun splitPoint(messages: List<ChatMessage>, keepTokens: Int): Int {
        var used = 0
        var i = messages.size
        while (i > 0) {
            val t = tokens(messages[i - 1])
            if (used + t > keepTokens) break
            used += t
            i--
        }
        while (i < messages.size && messages[i].role == "tool") i++
        return i
    }

    fun transcript(messages: List<ChatMessage>): String = messages.joinToString("\n") { m ->
        when (m.role) {
            "user" -> "USER: ${m.content}"
            "tool" -> "[result: ${m.content.orEmpty().let { if (it.length > 700) it.take(350) + " … " + it.takeLast(350) else it }}]"
            else -> "AGENT: ${m.content.orEmpty()} " + m.toolCalls.joinToString(" ") { "[used ${it.name} ${it.arguments.take(240)}]" }
        }
    }

    const val SUMMARY_PROMPT =
        "You summarize a coding session so that it can go on without the older messages. Write down: what the user asked for, in their words, with every limit they set; " +
            "decisions made and why; files created or changed and what is in them; commands that work for checking, testing and running; errors seen and how they were solved; " +
            "what is finished, and the exact next step. Keep file paths, names and error texts exact. Plain text, no introduction."
}
