package com.kodrix.zohaib.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** One entry of the agent panel. */
sealed class AgentItem {
    abstract val id: Long

    data class User(override val id: Long, val text: String) : AgentItem()
    data class Answer(override val id: Long, val text: String) : AgentItem()
    data class Notice(override val id: Long, val text: String, val isError: Boolean) : AgentItem()
    data class Step(
        override val id: Long,
        val callId: String,
        val tool: String,
        val summary: String,
        val state: State,
        val output: String = "",
    ) : AgentItem() {
        enum class State { RUNNING, OK, FAILED }
    }
}

data class ActiveProvider(val id: String, val model: String)

/** A step that waits for the user. */
class PendingApproval(val tool: String, val summary: String, val reason: String, val args: JsonObject, internal val answer: CompletableDeferred<Answer>) {
    enum class Answer { YES, ALWAYS, NO }

    val isCommand get() = tool == "run_command"
}

class PendingQuestion(val question: String, val options: List<String>, internal val answer: CompletableDeferred<String>)

/** The project the agent works in, with the platform's way to run commands there. */
class AgentProject(
    val files: ProjectFiles,
    val commands: CommandRunner,
    val editorProblems: suspend (path: String) -> String? = { null },
)

/** The coding agent as the app sees it: one chat in one project, as state that the panel draws. */
class AutoAgent(
    private val client: ModelClient,
    private val listProviders: suspend () -> List<ProviderInfo>,
    private val scope: CoroutineScope,
    /** Called after the agent changed files or ran a command, so that open editors can reload. */
    private val onProjectChanged: () -> Unit = {},
) {
    private val _items = MutableStateFlow<List<AgentItem>>(emptyList())
    val items = _items.asStateFlow()

    private val _streaming = MutableStateFlow("")
    val streaming = _streaming.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()

    private val _approval = MutableStateFlow<PendingApproval?>(null)
    val approval = _approval.asStateFlow()

    private val _question = MutableStateFlow<PendingQuestion?>(null)
    val question = _question.asStateFlow()

    private val _plan = MutableStateFlow<List<PlanStep>>(emptyList())
    val plan = _plan.asStateFlow()

    private val _changes = MutableStateFlow<List<ProjectFiles.Change>>(emptyList())
    val changes = _changes.asStateFlow()

    private val _mode = MutableStateFlow(AgentMode.AUTO)
    val mode = _mode.asStateFlow()

    private val _providers = MutableStateFlow<List<ProviderInfo>>(emptyList())
    val providers = _providers.asStateFlow()

    private val _active = MutableStateFlow<ActiveProvider?>(null)
    val active = _active.asStateFlow()

    /** Replaced by a new list for a new chat, so a run that is still stopping can't write into it. */
    private var history = mutableListOf<ChatMessage>()
    private val policy = AgentPolicy()
    private var project: AgentProject? = null
    private var job: Job? = null
    private var nextId = 0L

    /** Returns false when the server can't be reached yet. */
    suspend fun refreshProviders(): Boolean {
        val list = try {
            listProviders().filter { it.enabled && it.models.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        _providers.value = list
        val current = _active.value
        if (current == null || list.none { it.id == current.id && current.model in it.models }) {
            _active.value = list.firstOrNull()?.let { ActiveProvider(it.id, it.models.first()) }
        }
        return true
    }

    fun setProvider(id: String, model: String) { _active.value = ActiveProvider(id, model) }

    fun setMode(mode: AgentMode) { _mode.value = mode }

    /** Opens another project. Its chat starts empty: what was said about one project misleads in another. */
    fun setProject(next: AgentProject?) {
        if (next?.files?.root == project?.files?.root) return
        clear()
        project = next
    }

    fun send(text: String) {
        val message = text.trim()
        if (message.isEmpty() || _running.value) return
        add(AgentItem.User(id(), message))
        val target = project ?: return fail("Open a project first. The agent works inside a project folder.")
        val model = _active.value ?: return fail("No AI provider is set up yet.")
        _running.value = true
        _plan.value = emptyList()
        val previous = job
        val chat = history
        job = scope.launch {
            previous?.join() // a stopped run may still be finishing its last step
            try {
                val end = loop(target, model, chat).run(message)
                if (end == AgentLoop.End.STEP_LIMIT) notice("Paused after many steps. Send \"continue\" to go on.")
                if (end == AgentLoop.End.STUCK) notice("Paused, because the same step kept giving the same result. Tell the agent what to try, or send \"continue\".")
            } catch (e: CancellationException) {
                if (chat === history) notice("Stopped")
                throw e
            } catch (e: Exception) {
                fail(e.message ?: e.javaClass.simpleName)
            } finally {
                _streaming.value = ""
                _approval.value = null
                _question.value = null
                markUnfinished()
                if (chat === history) refreshChanges(target)
                _running.value = false
            }
        }
    }

    fun answer(approval: PendingApproval, answer: PendingApproval.Answer) { approval.answer.complete(answer) }
    fun answer(question: PendingQuestion, text: String) { question.answer.complete(text) }

    fun stop() { job?.cancel() }

    fun clear() {
        stop()
        project?.commands?.stopAll()
        project?.files?.keepAll()
        history = mutableListOf()
        policy.forgetAll()
        _items.value = emptyList()
        _plan.value = emptyList()
        _changes.value = emptyList()
    }

    fun undoChanges() {
        val p = project ?: return
        if (_running.value) return
        val n = p.files.undoAll()
        history.add(ChatMessage("user", "[Kodrix] The user undid all the file changes you made so far. Read files again before you edit them."))
        notice("Undid the changes to $n ${if (n == 1) "file" else "files"}")
        refreshChanges(p)
    }

    fun keepChanges() {
        project?.files?.keepAll()
        _changes.value = emptyList()
    }

    private fun loop(p: AgentProject, active: ActiveProvider, chat: MutableList<ChatMessage>) = AgentLoop(
        client = client,
        provider = active.id,
        model = active.model,
        tools = StandardTools.all,
        policy = policy,
        mode = { _mode.value },
        context = ToolContext(p.files, p.commands, ::askUser, { _plan.value = it }, p.editorProblems),
        events = Events(p),
        history = chat,
    )

    private suspend fun askUser(question: String, options: List<String>): String {
        val q = PendingQuestion(question, options, CompletableDeferred())
        _question.value = q
        try { return q.answer.await() } finally { _question.value = null }
    }

    private inner class Events(private val p: AgentProject) : AgentEvents {
        override fun textDelta(text: String) { _streaming.update { it + text } }
        override fun textReset() { _streaming.value = "" }
        override fun text(text: String) { _streaming.value = ""; add(AgentItem.Answer(id(), text)) }
        override fun notice(text: String) = this@AutoAgent.notice(text)

        override fun toolStarted(call: ToolCall, tool: Tool?, args: JsonObject) {
            _streaming.value = ""
            if (call.name == "update_plan") return
            add(AgentItem.Step(id(), call.id, call.name, tool?.summary(args).orEmpty(), AgentItem.Step.State.RUNNING))
        }

        override fun toolOutput(call: ToolCall, piece: String) = step(call) { it.copy(output = OutputBuffer.clean(it.output + piece).takeLast(4_000)) }

        override fun toolFinished(call: ToolCall, ok: Boolean, output: String) {
            val failed = !ok || (call.name == "run_command" && !output.endsWith("[exit code 0]") && "[background process" !in output)
            step(call) { it.copy(state = if (failed) AgentItem.Step.State.FAILED else AgentItem.Step.State.OK, output = output.take(12_000)) }
            if (ok && (call.name == "run_command" || call.name in setOf("edit_file", "write_file", "delete_file"))) refreshChanges(p)
        }

        override suspend fun approve(call: ToolCall, tool: Tool, args: JsonObject, reason: String): Boolean {
            val a = PendingApproval(tool.name, tool.summary(args), reason, args, CompletableDeferred())
            _approval.value = a
            val answer = try { a.answer.await() } finally { _approval.value = null }
            if (answer == PendingApproval.Answer.ALWAYS && a.isCommand) policy.remember(a.summary)
            return answer != PendingApproval.Answer.NO
        }
    }

    private fun refreshChanges(p: AgentProject) {
        _changes.value = p.files.changes()
        onProjectChanged()
    }

    private fun step(call: ToolCall, change: (AgentItem.Step) -> AgentItem.Step) = _items.update { list ->
        val i = list.indexOfLast { it is AgentItem.Step && it.callId == call.id }
        if (i < 0) list else list.toMutableList().also { it[i] = change(it[i] as AgentItem.Step) }
    }

    private fun markUnfinished() = _items.update { list ->
        list.map { if (it is AgentItem.Step && it.state == AgentItem.Step.State.RUNNING) it.copy(state = AgentItem.Step.State.FAILED) else it }
    }

    @Synchronized private fun id() = nextId++
    private fun add(item: AgentItem) = _items.update { it + item }
    private fun notice(text: String) = add(AgentItem.Notice(id(), text, false))
    private fun fail(text: String) = add(AgentItem.Notice(id(), text, true))
}
