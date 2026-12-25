package com.kodrix.zohaib.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

/** What the loop tells the outside world while it works. */
interface AgentEvents {
    fun textDelta(text: String) {}
    /** The streamed text so far is void: the request is being made again. */
    fun textReset() {}
    fun text(text: String) {}
    fun toolStarted(call: ToolCall, tool: Tool?, args: JsonObject) {}
    fun toolOutput(call: ToolCall, piece: String) {}
    fun toolFinished(call: ToolCall, ok: Boolean, output: String) {}
    fun notice(text: String) {}
    fun used(tokens: TokenUse) {}
    /** Every call so far has its result, so this is a good moment to save. */
    fun settled(messages: List<ChatMessage>) {}
    /** Asks the user about one step. */
    suspend fun approve(call: ToolCall, tool: Tool, args: JsonObject, reason: String): Boolean
}

/**
 * Asks the model, runs the tools it calls, gives it the results, and repeats until it answers in words.
 * [history] is everything the model has seen; every tool call in it always has a result, also after
 * a stop, because providers refuse a conversation where one is missing.
 */
class AgentLoop(
    private val client: ModelClient,
    private val provider: String,
    private val model: String,
    private val tools: List<Tool>,
    private val policy: AgentPolicy,
    private val mode: () -> AgentMode,
    private val context: ToolContext,
    private val events: AgentEvents,
    private val history: MutableList<ChatMessage>,
    private val maxSteps: Int = 150,
    private val window: Int = client.window(provider, model) ?: AgentContext.windowFor(provider, model),
    private val retryDelayMs: Long = 2_000,
    /** From an earlier message of the same chat; null makes new ones. */
    instructions: String? = null,
) {
    /** The same for the whole chat: providers charge a fraction for a request that begins like the last one. */
    var instructions: String = instructions ?: AgentPrompt.build(context.projects, context.app)
        private set

    enum class End { DONE, STEP_LIMIT, STUCK }

    private val byName = tools.associateBy { it.name }
    private val definitions = tools.map { it.definition() }
    private val editTools = tools.filter { it.kind == ToolKind.EDIT }.map { it.name }.toSet()

    suspend fun run(userText: String): End {
        history.add(ChatMessage("user", userText))
        var uncheckedEdits = false
        var reminded = false
        var emptyAnswers = 0
        val repeats = RepeatWatch()

        for (step in 1..maxSteps) {
            makeRoom()
            val reply = ask()
            reply.usage?.let(events::used)
            val text = reply.content?.trim().orEmpty()
            if (text.isEmpty() && reply.toolCalls.isEmpty()) {
                if (++emptyAnswers > 2) throw ModelException(0, "The model keeps sending empty answers")
                history.add(ChatMessage("user", "[Kodrix] Your last answer was empty. Go on with the work, or say what is finished."))
                continue
            }
            history.add(ChatMessage("assistant", reply.content, toolCalls = reply.toolCalls, raw = reply.raw))
            if (text.isNotEmpty()) events.text(text)

            if (reply.toolCalls.isEmpty()) {
                if (reply.finishReason == "length") {
                    history.add(ChatMessage("user", "[Kodrix] Your answer was cut off at the length limit. Go on from where it stopped."))
                    continue
                }
                if (uncheckedEdits && !reminded && canCheck()) {
                    reminded = true
                    history.add(ChatMessage("user", "[Kodrix] You changed code but ran nothing after the last change. Check it now with the project's checks, its tests or by running it, and fix what fails. If it can't be checked here, say why in one sentence."))
                    continue
                }
                return End.DONE
            }

            // From here every call gets a result, also when the user stops the run.
            var next = 0
            var stuck = false
            try {
                while (next < reply.toolCalls.size) {
                    val call = reply.toolCalls[next]
                    val (ok, output) = runCall(call, reply.finishReason == "length")
                    if (ok && call.name in editTools) uncheckedEdits = true
                    if (call.name == "run_command") uncheckedEdits = false
                    // Looking at a quiet background process again and again is normal.
                    val n = if (call.name == "background_process") 1 else repeats.note(call, output)
                    val shown = if (n == RepeatWatch.WARN) "$output\n[Kodrix] You have made this same call $n times with the same result. Try something different." else output
                    history.add(ChatMessage("tool", shown, toolCallId = call.id, name = call.name))
                    next++
                    if (n >= RepeatWatch.STOP) stuck = true
                }
            } finally {
                for (i in next until reply.toolCalls.size) {
                    val c = reply.toolCalls[i]
                    history.add(ChatMessage("tool", "Not finished: the user stopped the run here.", toolCallId = c.id, name = c.name))
                }
            }
            events.settled(history)
            if (stuck) return End.STUCK
        }
        return End.STEP_LIMIT
    }

    private fun canCheck() = context.projects.any { ProjectChecks.detect(it.files.root).isNotEmpty() }

    private fun checksAt(args: JsonObject) = try { ProjectChecks.detect(context.at(args).files.root).map { it.command } } catch (_: ToolError) { emptyList() }

    private suspend fun runCall(call: ToolCall, answerWasCut: Boolean): Pair<Boolean, String> {
        val tool = byName[call.name]
        val args = try {
            agentJson.parseToJsonElement(call.arguments) as? JsonObject
        } catch (_: Exception) { null }
        events.toolStarted(call, tool, args ?: JsonObject(emptyMap()))
        val result: Pair<Boolean, String> = when {
            tool == null -> false to "There is no tool named ${call.name}. You have: ${byName.keys.joinToString(", ")}"
            args == null -> false to if (answerWasCut) "The call was cut off at the length limit, so nothing was done. Write the file in smaller parts: create it with the first part, then add the rest with edit_file."
                else "The arguments are not valid JSON, so nothing was done. Send the call again."
            else -> {
                val decision = policy.decide(mode(), tool, args, if (tool.kind == ToolKind.COMMAND) checksAt(args) else emptyList())
                if (decision is Decision.Ask && !events.approve(call, tool, args, decision.reason)) {
                    false to "The user refused this step. Don't try to get the same effect another way. Go on without it, or say what you need."
                } else try {
                    true to tool.execute(args, context.withOutput { events.toolOutput(call, it) })
                } catch (e: CancellationException) {
                    events.toolFinished(call, false, "Stopped")
                    throw e
                } catch (e: ToolError) {
                    false to "ERROR: ${e.message}"
                } catch (e: Exception) {
                    false to "ERROR: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
        events.toolFinished(call, result.first, result.second)
        return result
    }

    private val system get() = ChatMessage("system", instructions)

    private suspend fun ask(): ChatResponse {
        var tries = 0
        var madeRoom = false
        while (true) {
            try {
                return client.chat(provider, model, listOf(system) + history, definitions, events::textDelta)
            } catch (e: ModelException) {
                events.textReset()
                if (e.isContextFull && !madeRoom) {
                    madeRoom = true
                    summarize()
                    continue
                }
                if (e.isAboutThinking && history.any { it.raw != null }) {
                    dropSignedThinking()
                    continue
                }
                if (!e.isTemporary || ++tries > 4) throw e
                val wait = retryDelayMs shl (tries - 1)
                events.notice("${e.message}. Trying again in ${(wait + 999) / 1000} s")
                delay(wait)
            }
        }
    }

    /** Signed thinking is only valid behind exactly the text it was written after. */
    private fun dropSignedThinking() { for (i in history.indices) if (history[i].raw != null) history[i] = history[i].copy(raw = null) }

    private fun used() = AgentContext.tokens(system) + AgentContext.tokensOf(definitions) + AgentContext.tokens(history)

    private suspend fun makeRoom() {
        val limit = (window * AgentContext.COMPACT_AT).toInt()
        if (used() <= limit) return
        val shorter = AgentContext.shortenOldResults(history)
        history.clear()
        history.addAll(shorter)
        dropSignedThinking()
        if (used() > limit * 3 / 4) summarize()
    }

    private suspend fun summarize() {
        val split = AgentContext.splitPoint(history, window / 5)
        if (split <= 1) return
        val old = history.subList(0, split).toList()
        val recent = history.subList(split, history.size).toList()
        val room = window * 3 // characters: about three quarters of the window
        val transcript = AgentContext.transcript(old).let { if (it.length > room) it.take(room / 4) + "\n[...]\n" + it.takeLast(room * 3 / 4) else it }
        val summary = try {
            client.chat(provider, model, listOf(ChatMessage("system", AgentContext.SUMMARY_PROMPT), ChatMessage("user", transcript)), emptyList()) {}.content
        } catch (e: ModelException) { null }
        // Without a summary the requests themselves are still kept, so the task isn't lost.
        val notes = summary?.takeIf { it.isNotBlank() }
            ?: ("What the user asked for so far:\n" + old.filter { it.role == "user" }.joinToString("\n") { "- " + it.content.orEmpty().take(2_000) })
        history.clear()
        history.add(ChatMessage("user", "[Kodrix] The earlier part of this chat was summarized to save space:\n$notes"))
        if (recent.firstOrNull()?.role != "assistant") history.add(ChatMessage("assistant", "Understood. I'll go on from there."))
        history.addAll(recent)
        dropSignedThinking()
        // The start changes anyway now, so this is the moment to look at the projects again.
        instructions = AgentPrompt.build(context.projects, context.app)
        events.notice("Summarized the earlier part of this chat to make room")
    }
}

/** Notices when the same call keeps giving the same result. The idea is from Zohara Agent's StepWatch. */
class RepeatWatch {
    private val counts = LinkedHashMap<Int, Int>()

    fun note(call: ToolCall, output: String): Int {
        val key = (call.name + "\u0000" + call.arguments + "\u0000" + output).hashCode()
        val n = (counts.remove(key) ?: 0) + 1
        counts[key] = n
        if (counts.size > 12) counts.remove(counts.keys.first())
        return n
    }

    companion object {
        const val WARN = 3
        const val STOP = 6
    }
}
