package com.kodrix.zohaib.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Claude Code over its JSON stream mode, the one its own Agent SDK uses. [launch] starts the user's
 * installed, unmodified program with the given arguments. This class never sees or handles the sign-in.
 */
class ClaudeCode(private val launch: (args: List<String>, folder: File) -> ProcessBuilder) : CliAgent {
    override val id = "claude-code"
    override val label = "Claude Code"

    /** For its own commands, such as the sign-in. Errors come in the same stream. */
    fun start(args: List<String>, folder: File): Process = launch(args, folder).redirectErrorStream(true).start()

    override suspend fun turn(turn: CliTurn, events: CliEvents): CliResult = withContext(Dispatchers.IO) {
        val mode = turn.mode()
        val args = buildList {
            addAll(listOf("-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--include-partial-messages"))
            addAll(listOf("--permission-prompt-tool", "stdio", "--permission-mode", modeName(mode)))
            if (mode == AgentMode.FULL) add("--allow-dangerously-skip-permissions")
            turn.conversation?.let { addAll(listOf("--resume", it)) }
            turn.model?.let { addAll(listOf("--model", it)) }
            if (turn.notes.isNotEmpty()) addAll(listOf("--append-system-prompt", turn.notes))
            turn.otherFolders.forEach { addAll(listOf("--add-dir", it.path)) }
        }
        val errors = StringBuilder()
        val process = launch(args, turn.folder).redirectErrorStream(false).start()
        val lines = Channel<String>(Channel.UNLIMITED)
        thread(name = "claude-code-output", isDaemon = true) {
            try { process.inputStream.bufferedReader().useLines { l -> l.forEach { lines.trySend(it) } } } catch (_: IOException) { }
            lines.close()
        }
        val errorReader = thread(name = "claude-code-errors", isDaemon = true) {
            try {
                process.errorStream.bufferedReader().useLines { l -> l.forEach { synchronized(errors) { if (errors.length < 4_000) errors.append(it).append('\n') } } }
            } catch (_: IOException) { }
        }
        val talk = Conversation(process, turn, events)
        try {
            talk.start(turn.text)
            coroutineScope {
                for (line in lines) {
                    if (line.startsWith(ProcessTree.PID_MARK)) { talk.pid = line.removePrefix(ProcessTree.PID_MARK).trim().toIntOrNull(); continue }
                    val message = try { agentJson.parseToJsonElement(line) as? JsonObject } catch (_: Exception) { null } ?: continue
                    if (message["type"].textOrNull() == "control_request") launch { talk.request(message) } else talk.message(message)
                    if (talk.result != null) break
                }
                // Anything it still asks for belongs to a turn that is over.
                coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
            }
            errorReader.join(500)
            talk.result ?: CliResult(talk.conversation, synchronized(errors) { errors.toString() }.trim().lines().takeLast(5).joinToString("\n").ifEmpty { "Claude Code ended without an answer" })
        } catch (e: CancellationException) {
            withContext(NonCancellable) { talk.interrupt() }
            throw e
        } finally {
            withContext(NonCancellable) {
                try { process.outputStream.close() } catch (_: IOException) { }
                // It saves the conversation while it closes.
                var waited = 0
                while (ProcessTree.isAlive(process) && waited < 3_000) { delay(50); waited += 50 }
                if (ProcessTree.isAlive(process)) ProcessTree.kill(process, talk.pid)
            }
        }
    }

    private class Conversation(private val process: Process, private val turn: CliTurn, private val events: CliEvents) {
        @Volatile var pid: Int? = null
        var conversation: String? = turn.conversation
        var result: CliResult? = null
        private var signInMissing = false
        private val oneAtATime = Mutex()
        private val started = HashSet<String>()

        fun start(text: String) {
            send(buildJsonObject {
                put("type", "control_request")
                put("request_id", "kodrix-init")
                put("request", buildJsonObject {
                    put("subtype", "initialize")
                    // Called before each edit, so that Kodrix can keep the file as it was.
                    put("hooks", buildJsonObject {
                        put("PreToolUse", buildJsonArray {
                            add(buildJsonObject {
                                put("matcher", EDIT_TOOLS.joinToString("|"))
                                put("hookCallbackIds", buildJsonArray { add(JsonPrimitive("before-edit")) })
                            })
                        })
                    })
                })
            })
            send(buildJsonObject {
                put("type", "user")
                put("message", buildJsonObject { put("role", "user"); put("content", text) })
                put("parent_tool_use_id", null as String?)
                put("session_id", conversation.orEmpty())
            })
        }

        @Synchronized
        private fun send(o: JsonObject) {
            try {
                process.outputStream.write((o.toString() + "\n").toByteArray())
                process.outputStream.flush()
            } catch (_: IOException) { /* it has ended; the reader notices */ }
        }

        suspend fun interrupt() {
            send(buildJsonObject {
                put("type", "control_request")
                put("request_id", "kodrix-stop")
                put("request", buildJsonObject { put("subtype", "interrupt") })
            })
            delay(300)
        }

        fun message(m: JsonObject) {
            m["session_id"].textOrNull()?.takeIf { it.isNotEmpty() }?.let { conversation = it }
            // What its helper agents do is shown as the one step that started them.
            if (m["parent_tool_use_id"].textOrNull() != null) return
            when (m["type"].textOrNull()) {
                "stream_event" -> {
                    val delta = (m["event"] as? JsonObject)?.get("delta") as? JsonObject
                    if (delta?.get("type").textOrNull() == "text_delta") events.textDelta(delta!!["text"].textOrNull().orEmpty())
                }
                "assistant" -> {
                    if (m["error"].textOrNull() == "authentication_failed") signInMissing = true
                    blocks(m).forEach { b ->
                        when (b["type"].textOrNull()) {
                            "text" -> b["text"].textOrNull()?.trim()?.takeIf { it.isNotEmpty() && !signInMissing }?.let(events::text)
                            "tool_use" -> toolUse(b["id"].textOrNull().orEmpty(), b["name"].textOrNull().orEmpty(), b["input"] as? JsonObject ?: EMPTY)
                        }
                    }
                }
                "user" -> blocks(m).filter { it["type"].textOrNull() == "tool_result" }.forEach { b ->
                    val callId = b["tool_use_id"].textOrNull().orEmpty()
                    if (callId in started) events.toolFinished(callId, b["is_error"].textOrNull() != "true", plain(b["content"]))
                }
                "result" -> {
                    val failed = m["is_error"].textOrNull() == "true"
                    val said = m["result"].textOrNull() ?: (m["errors"] as? JsonArray)?.joinToString("\n") { it.textOrNull().orEmpty() }
                    val u = m["usage"] as? JsonObject
                    fun n(name: String) = u?.get(name).textOrNull()?.toLongOrNull() ?: 0
                    val cached = n("cache_read_input_tokens")
                    result = CliResult(
                        conversation, if (failed) said?.ifEmpty { null } ?: "Claude Code stopped: ${m["subtype"].textOrNull()}" else null, signInMissing,
                        TokenUse(n("input_tokens") + n("cache_creation_input_tokens") + cached, cached, n("output_tokens")),
                    )
                }
            }
        }

        private fun toolUse(callId: String, name: String, input: JsonObject) {
            if (name == "TodoWrite") {
                events.plan((input["todos"] as? JsonArray).orEmpty().mapNotNull { t ->
                    val o = t as? JsonObject ?: return@mapNotNull null
                    PlanStep(o["content"].textOrNull() ?: return@mapNotNull null, when (o["status"].textOrNull()) {
                        "completed" -> PlanStep.State.DONE
                        "in_progress" -> PlanStep.State.DOING
                        else -> PlanStep.State.TODO
                    })
                })
                return
            }
            if (name == "AskUserQuestion") return
            started.add(callId)
            events.toolStarted(callId, TOOL_NAMES[name] ?: name, summary(name, input))
        }

        /** Something it wants from Kodrix: a permission, an answer from the user, or the note before an edit. */
        suspend fun request(m: JsonObject) {
            val requestId = m["request_id"].textOrNull() ?: return
            val r = m["request"] as? JsonObject ?: return
            val answer: JsonObject = when (r["subtype"].textOrNull()) {
                "hook_callback" -> {
                    val input = (r["input"] as? JsonObject)?.get("tool_input") as? JsonObject
                    (input?.get("file_path").textOrNull() ?: input?.get("notebook_path").textOrNull())?.let { events.beforeEdit(resolve(it)) }
                    EMPTY
                }
                "can_use_tool" -> oneAtATime.withLock { permission(r) }
                else -> return send(buildJsonObject {
                    put("type", "control_response")
                    put("response", buildJsonObject { put("subtype", "error"); put("request_id", requestId); put("error", "Kodrix doesn't support this request") })
                })
            }
            send(buildJsonObject {
                put("type", "control_response")
                put("response", buildJsonObject { put("subtype", "success"); put("request_id", requestId); put("response", answer) })
            })
        }

        private suspend fun permission(r: JsonObject): JsonObject {
            val name = r["tool_name"].textOrNull().orEmpty()
            val input = r["input"] as? JsonObject ?: EMPTY
            if (name == "AskUserQuestion") return allow(JsonObject(input + ("answers" to answers(input))))
            // Offered rules are kept for this session only, never written into the project's settings.
            val rules = (r["permission_suggestions"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .filter { it["type"].textOrNull() == "addRules" }
                .map { JsonObject(it + ("destination" to JsonPrimitive("session"))) }
            val why = r["decision_reason"].textOrNull()?.replaceFirstChar { it.lowercase() }?.trimEnd('.')
                ?: if (name == "Bash") "it runs a command" else if (name in EDIT_TOOLS) "it changes a file" else "Claude Code wants to use $name"
            val answer = events.approve(TOOL_NAMES[name] ?: name, summary(name, input), why, input, rules.isNotEmpty())
            return when (answer) {
                CliAnswer.NO -> buildJsonObject { put("behavior", "deny"); put("message", "The user refused this step. Don't try to get the same effect another way.") }
                CliAnswer.YES -> allow(input)
                CliAnswer.ALWAYS -> JsonObject(allow(input) + ("updatedPermissions" to JsonArray(rules)))
            }
        }

        private fun allow(input: JsonObject) = buildJsonObject { put("behavior", "allow"); put("updatedInput", input) }

        private suspend fun answers(input: JsonObject): JsonObject = buildJsonObject {
            for (q in (input["questions"] as? JsonArray).orEmpty()) {
                val o = q as? JsonObject ?: continue
                val question = o["question"].textOrNull() ?: continue
                val options = (o["options"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("label").textOrNull() }
                put(question, events.ask(question, options))
            }
        }

        private fun resolve(path: String) = File(path).let { if (it.isAbsolute) it else File(turn.folder, path) }

        private fun summary(name: String, input: JsonObject): String {
            val file = input["file_path"].textOrNull() ?: input["notebook_path"].textOrNull()
            if (file != null) return resolve(file).path.removePrefix(turn.folder.path + "/")
            return when (name) {
                "Bash" -> input["command"].textOrNull()
                "WebFetch" -> input["url"].textOrNull()
                else -> SUMMARY_FIELDS.firstNotNullOfOrNull { input[it].textOrNull() }
            }.orEmpty()
        }
    }

    companion object {
        private val EMPTY = JsonObject(emptyMap())
        private val EDIT_TOOLS = listOf("Edit", "Write", "NotebookEdit")
        /** Its tools under the names the panel already knows. */
        private val TOOL_NAMES = mapOf(
            "Bash" to "run_command", "Read" to "read_file", "Edit" to "edit_file", "Write" to "write_file", "NotebookEdit" to "edit_file",
            "Grep" to "search", "Glob" to "find_files", "WebFetch" to "web_page", "WebSearch" to "web_search", "Task" to "helper", "Agent" to "helper",
        )
        private val SUMMARY_FIELDS = listOf("description", "query", "pattern", "skill", "prompt", "name")

        fun modeName(mode: AgentMode) = when (mode) {
            AgentMode.ASK -> "default"
            AgentMode.EDIT -> "acceptEdits"
            AgentMode.FULL -> "bypassPermissions"
        }

        private fun blocks(m: JsonObject): List<JsonObject> {
            val content = (m["message"] as? JsonObject)?.get("content") as? JsonArray ?: return emptyList()
            return content.mapNotNull { it as? JsonObject }
        }

        private fun plain(content: JsonElement?): String = content.textOrNull()
            ?: (content as? JsonArray)?.joinToString("\n") { (it as? JsonObject)?.get("text").textOrNull().orEmpty() }.orEmpty()
    }
}
