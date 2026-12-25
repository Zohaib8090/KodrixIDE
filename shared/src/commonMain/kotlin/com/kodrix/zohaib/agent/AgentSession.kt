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
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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
class PendingApproval(val tool: String, val summary: String, val reason: String, val args: JsonObject, val canRemember: Boolean, internal val answer: CompletableDeferred<Answer>) {
    enum class Answer { YES, ALWAYS, NO }

    val isCommand get() = tool == "run_command"
}

class PendingQuestion(val question: String, val options: List<String>, internal val answer: CompletableDeferred<String>)

/** A project folder, with the platform's way to run commands there. */
class AgentProject(
    val files: ProjectFiles,
    val commands: CommandRunner,
    val name: String = files.root.name,
    val editorProblems: suspend (path: String) -> String? = { null },
)

/** What a session needs from the app around it. */
interface AgentHost {
    val scope: CoroutineScope
    val app: KodrixApp? get() = null
    /** Where a program works when no project is open. */
    val scratch: File
    /** Opens the project for one session; null when there is none by that name. */
    fun open(project: String): AgentProject?
    fun create(project: String): AgentProject
    /** Another vendor's program with this provider id, when it is installed. */
    fun cli(id: String): CliAgent? = null
    /** Files changed or a command ran, so open editors can reload. */
    fun changed() {}
    fun save(session: AgentSession) {}
}

/** One change the session made, with the project it is in. */
data class SessionChange(val project: String, val change: ProjectFiles.Change)

/**
 * One chat with the agent, as state that the panel draws. It has its own mode, model and projects, and
 * goes on working while another session is on the screen.
 */
class AgentSession internal constructor(saved: SavedSession, private val client: ModelClient, private val host: AgentHost) {
    val id = saved.info.id
    /** The project it belongs to; empty for a chat without one. */
    val project = saved.info.project

    private val _title = MutableStateFlow(saved.info.title)
    val title = _title.asStateFlow()
    private val _items = MutableStateFlow(saved.items)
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
    private val _changes = MutableStateFlow<List<SessionChange>>(emptyList())
    val changes = _changes.asStateFlow()
    private val _mode = MutableStateFlow(saved.mode)
    val mode = _mode.asStateFlow()
    private val _provider = MutableStateFlow(saved.provider)
    val provider = _provider.asStateFlow()
    private val _usage = MutableStateFlow(saved.usage)
    val usage = _usage.asStateFlow()
    /** The last answer said that the vendor's program has no sign-in. */
    private val _needsSignIn = MutableStateFlow(false)
    val needsSignIn = _needsSignIn.asStateFlow()

    private val home: AgentProject? = if (project.isEmpty()) null else host.open(project)
    private val _others = MutableStateFlow(saved.otherProjects.mapNotNull { host.open(it) })
    /** Names of the other projects that this session may use. */
    val otherProjects: List<String> get() = _others.value.map { it.name }

    private val history = saved.history.toMutableList()
    /** A copy that only the running job replaces, so saving from the screen never reads a half-changed list. */
    @Volatile private var settled: List<ChatMessage> = saved.history
    private val conversations = ConcurrentHashMap(saved.conversations)
    private val policy = AgentPolicy()
    @Volatile private var instructions = saved.instructions
    private var job: Job? = null
    private var nextId = (saved.items.maxOfOrNull { it.id } ?: -1) + 1
    @Volatile private var updatedAt = saved.info.updatedAt
    @Volatile private var lastSave = 0L

    val info get() = SessionInfo(id, _title.value, project, updatedAt)
    val isEmpty get() = _items.value.isEmpty()

    fun snapshot() = SavedSession(info, _mode.value, _provider.value, otherProjects, _items.value, settled, conversations.toMap(), _usage.value, instructions)

    fun setProvider(provider: ActiveProvider) { _provider.value = provider; _needsSignIn.value = false; save() }

    fun setMode(mode: AgentMode) { _mode.value = mode; save() }

    /** The user adds a project here themselves, which is the permission. Not while it works: the chat is being written. */
    fun addProject(name: String) {
        if (_running.value || name == project || name in otherProjects) return
        val p = host.open(name) ?: return
        _others.update { it + p }
        if (!isEmpty) { // the instructions of a running chat stay as they are, so it is told in the chat
            history.add(ChatMessage("user", "[Kodrix] The user also opened the project $name for this session. Pass project=\"$name\" to work in it."))
            history.add(ChatMessage("assistant", "Understood."))
            settled = history.toList()
        }
        save()
    }

    fun removeProject(name: String) {
        if (_running.value) return
        _others.update { list -> list.filter { it.name != name } }
        save()
    }

    fun send(text: String) {
        val message = text.trim()
        if (message.isEmpty() || _running.value) return
        if (_title.value.isEmpty()) _title.value = message.lineSequence().first().take(60)
        add(AgentItem.User(id(), message))
        val target = _provider.value ?: return fail("Add an API key or connect a coding program first.")
        _running.value = true
        _needsSignIn.value = false
        _plan.value = emptyList()
        updatedAt = System.currentTimeMillis()
        save()
        val previous = job
        job = host.scope.launch {
            previous?.join() // a stopped run may still be finishing its last step
            try {
                val cli = host.cli(target.id)
                if (cli != null) runProgram(cli, target, message) else runLoop(target, message)
            } catch (e: CancellationException) {
                notice("Stopped")
                throw e
            } catch (e: Exception) {
                fail(e.message ?: e.javaClass.simpleName)
            } finally {
                _streaming.value = ""
                _approval.value = null
                _question.value = null
                markUnfinished()
                refreshChanges()
                settled = history.toList()
                updatedAt = System.currentTimeMillis()
                _running.value = false
                save()
            }
        }
    }

    private suspend fun runLoop(target: ActiveProvider, message: String) {
        val context = ToolContext(home, ::askUser, { _plan.value = it }, { _others.value }, host.app, ::openProject)
        val loop = AgentLoop(client, target.id, target.model, StandardTools.all, policy, { _mode.value }, context, Events(), history, instructions = instructions)
        instructions = loop.instructions
        val end = try { loop.run(message) } finally { instructions = loop.instructions }
        if (end == AgentLoop.End.STEP_LIMIT) notice("Paused after many steps. Send \"continue\" to go on.")
        if (end == AgentLoop.End.STUCK) notice("Paused, because the same step kept giving the same result. Tell the agent what to try, or send \"continue\".")
    }

    private suspend fun runProgram(cli: CliAgent, target: ActiveProvider, message: String) {
        val known = conversations[cli.id]
        val folder = home?.files?.root ?: host.scratch.apply { mkdirs() }
        // Its own history starts where the user first picked it; what was said before goes along once.
        val text = if (known == null && history.isNotEmpty()) "Earlier in this chat, with another model:\n${AgentContext.transcript(history).takeLast(20_000)}\n\nNow the user says:\n$message" else message
        val result = cli.turn(
            CliTurn(text, folder, { _mode.value }, known, target.model.takeUnless { it.isEmpty() || it == "default" }, _others.value.map { it.files.root }, AgentPrompt.deviceNotes(host.app)),
            Program(),
        )
        result.conversation?.let { conversations[cli.id] = it }
        result.usage?.let { u -> _usage.update { it + u } }
        _needsSignIn.value = result.needsSignIn
        if (result.needsSignIn) fail("${cli.label} isn't signed in yet.") else result.error?.let { fail(it) }
        // So that a switch to another model later knows what happened here.
        history.add(ChatMessage("user", message))
        val said = _items.value.takeLastWhile { it !is AgentItem.User }.filterIsInstance<AgentItem.Answer>().joinToString("\n") { it.text }
        history.add(ChatMessage("assistant", said.ifEmpty { "(no answer)" }))
    }

    fun answer(approval: PendingApproval, answer: PendingApproval.Answer) { approval.answer.complete(answer) }
    fun answer(question: PendingQuestion, text: String) { question.answer.complete(text) }

    fun stop() { job?.cancel() }

    /** Ends everything it started. */
    internal fun close() {
        stop()
        projects().forEach { it.commands.stopAll() }
    }

    fun undoChanges() {
        if (_running.value) return
        val n = projects().sumOf { it.files.undoAll() }
        history.add(ChatMessage("user", "[Kodrix] The user undid all the file changes you made so far. Read files again before you edit them."))
        history.add(ChatMessage("assistant", "Understood."))
        settled = history.toList()
        notice("Undid the changes to $n ${if (n == 1) "file" else "files"}")
        refreshChanges()
        save()
    }

    fun keepChanges() {
        projects().forEach { it.files.keepAll() }
        _changes.value = emptyList()
    }

    private fun projects() = listOfNotNull(home) + _others.value

    private suspend fun openProject(name: String, create: Boolean): AgentProject {
        projects().firstOrNull { it.name == name }?.let { return it }
        val p = host.open(name) ?: if (create) host.create(name) else throw ToolError("There is no project named $name. Projects: ${host.app?.projectNames()?.joinToString().orEmpty()}. To make a new one, pass create=true.")
        _others.update { it + p }
        return p
    }

    private suspend fun askUser(question: String, options: List<String>): String {
        val q = PendingQuestion(question, options, CompletableDeferred())
        _question.value = q
        try { return q.answer.await() } finally { _question.value = null }
    }

    private suspend fun approve(tool: String, summary: String, reason: String, args: JsonObject, canRemember: Boolean): PendingApproval.Answer {
        val a = PendingApproval(tool, summary, reason, args, canRemember, CompletableDeferred())
        _approval.value = a
        return try { a.answer.await() } finally { _approval.value = null }
    }

    private fun toolStarted(callId: String, tool: String, summary: String) {
        _streaming.value = ""
        add(AgentItem.Step(id(), callId, tool, summary, AgentItem.Step.State.RUNNING))
    }

    private fun toolFinished(callId: String, tool: String, ok: Boolean, output: String) {
        step(callId) { it.copy(state = if (ok) AgentItem.Step.State.OK else AgentItem.Step.State.FAILED, output = output.take(12_000)) }
        if (tool in CHANGING) refreshChanges()
    }

    private inner class Events : AgentEvents {
        override fun textDelta(text: String) { _streaming.update { it + text } }
        override fun textReset() { _streaming.value = "" }
        override fun text(text: String) { _streaming.value = ""; add(AgentItem.Answer(id(), text)) }
        override fun notice(text: String) = this@AgentSession.notice(text)
        override fun used(tokens: TokenUse) { _usage.update { it + tokens } }

        override fun toolStarted(call: ToolCall, tool: Tool?, args: JsonObject) {
            _streaming.value = ""
            if (call.name != "update_plan") toolStarted(call.id, call.name, tool?.summary(args).orEmpty())
        }

        override fun toolOutput(call: ToolCall, piece: String) = step(call.id) { it.copy(output = OutputBuffer.clean(it.output + piece).takeLast(4_000)) }

        override fun toolFinished(call: ToolCall, ok: Boolean, output: String) {
            val failed = !ok || (call.name == "run_command" && !output.endsWith("[exit code 0]") && "[background process" !in output)
            toolFinished(call.id, call.name, !failed, output)
        }

        override fun settled(messages: List<ChatMessage>) {
            settled = messages.toList()
            // Often enough that little is lost when Android ends the app, not so often that it slows the work.
            if (System.currentTimeMillis() - lastSave > 5_000) save()
        }

        override suspend fun approve(call: ToolCall, tool: Tool, args: JsonObject, reason: String): Boolean {
            val answer = approve(tool.name, tool.summary(args), reason, args, tool.kind == ToolKind.COMMAND)
            if (answer == PendingApproval.Answer.ALWAYS && tool.kind == ToolKind.COMMAND) policy.remember(args.optionalString("command"))
            return answer != PendingApproval.Answer.NO
        }
    }

    private inner class Program : CliEvents {
        private val names = ConcurrentHashMap<String, String>()
        override fun textDelta(text: String) { _streaming.update { it + text } }
        override fun text(text: String) { _streaming.value = ""; add(AgentItem.Answer(id(), text)) }
        override fun plan(steps: List<PlanStep>) { _plan.value = steps }
        override fun toolStarted(callId: String, tool: String, summary: String) { names[callId] = tool; this@AgentSession.toolStarted(callId, tool, summary) }
        override fun toolFinished(callId: String, ok: Boolean, output: String) = this@AgentSession.toolFinished(callId, names[callId].orEmpty(), ok, output)
        override fun beforeEdit(file: File) = projects().forEach { it.files.aboutToChange(file) }
        override suspend fun ask(question: String, options: List<String>) = askUser(question, options)
        override suspend fun approve(tool: String, summary: String, reason: String, args: JsonObject, canRemember: Boolean) =
            when (this@AgentSession.approve(tool, summary, reason, args, canRemember)) {
                PendingApproval.Answer.YES -> CliAnswer.YES
                PendingApproval.Answer.ALWAYS -> CliAnswer.ALWAYS
                PendingApproval.Answer.NO -> CliAnswer.NO
            }
    }

    private fun refreshChanges() {
        _changes.value = projects().flatMap { p -> p.files.changes().map { SessionChange(p.name, it) } }
        host.changed()
    }

    private fun save() {
        if (isEmpty) return // an untouched new chat isn't worth keeping
        lastSave = System.currentTimeMillis()
        host.save(this)
    }

    private fun step(callId: String, change: (AgentItem.Step) -> AgentItem.Step) = _items.update { list ->
        val i = list.indexOfLast { it is AgentItem.Step && it.callId == callId }
        if (i < 0) list else list.toMutableList().also { it[i] = change(it[i] as AgentItem.Step) }
    }

    private fun markUnfinished() = _items.update { list ->
        list.map { if (it is AgentItem.Step && it.state == AgentItem.Step.State.RUNNING) it.copy(state = AgentItem.Step.State.FAILED) else it }
    }

    @Synchronized private fun id() = nextId++
    private fun add(item: AgentItem) = _items.update { it + item }
    private fun notice(text: String) = add(AgentItem.Notice(id(), text, false))
    private fun fail(text: String) = add(AgentItem.Notice(id(), text, true))

    private companion object {
        val CHANGING = setOf("run_command", "edit_file", "write_file", "delete_file")
    }
}
