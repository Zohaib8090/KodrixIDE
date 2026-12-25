package com.kodrix.zohaib.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * The agent as the app sees it: the sessions of the open project, one of which is on the screen.
 * Sessions of any project keep working in the background.
 */
class AutoAgent(
    private val client: ModelClient,
    private val listProviders: suspend () -> List<ProviderInfo>,
    private val store: SessionStore,
    host: AgentHost,
) {
    private val host = object : AgentHost by host {
        override fun save(session: AgentSession) {
            if (session.id in deleted) return
            store.save(session.snapshot())
            refreshList()
        }
    }
    private val live = LinkedHashMap<String, AgentSession>()
    private val deleted = HashSet<String>()
    private var project = ""

    private val _current = MutableStateFlow(fresh())
    /** The session on the screen. */
    val current = _current.asStateFlow()

    private val _sessions = MutableStateFlow<List<SessionInfo>>(emptyList())
    /** The open project's saved sessions, newest first, then the chats without a project. */
    val sessions = _sessions.asStateFlow()

    private val _providers = MutableStateFlow<List<ProviderInfo>>(emptyList())
    val providers = _providers.asStateFlow()

    /** Returns false when the list can't be had yet. */
    suspend fun refreshProviders(): Boolean {
        val list = try {
            listProviders().filter { it.enabled && it.models.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        _providers.value = list
        pickProvider(_current.value)
        return true
    }

    /** Shows the newest session of [name], or a new one. An empty name means that no project is open. */
    @Synchronized
    fun setProject(name: String) {
        if (name == project && _current.value.project == name) return
        project = name
        refreshList()
        val last = _sessions.value.firstOrNull { it.project == name }
        if (last != null) openSession(last.id) else newSession()
    }

    /** A new session starts careful, with the model used last. */
    @Synchronized
    fun newSession() {
        if (_current.value.isEmpty && _current.value.project == project) return
        show(fresh(_current.value.provider.value))
    }

    @Synchronized
    fun openSession(id: String) {
        if (id == _current.value.id) return
        val s = live[id] ?: store.load(id)?.let { AgentSession(it, client, host) } ?: return
        show(s)
    }

    @Synchronized
    fun deleteSession(id: String) {
        deleted.add(id)
        live.remove(id)?.close()
        store.delete(id)
        refreshList()
        if (_current.value.id == id) {
            _current.value.close()
            val next = _sessions.value.firstOrNull { it.project == project }
            if (next != null) openSession(next.id) else show(fresh(_current.value.provider.value))
        }
    }

    /** The live session with this id, to show in the list whether it is working or waiting. */
    @Synchronized fun liveSession(id: String): AgentSession? = live[id]

    @Synchronized fun stopAll() = live.values.forEach { it.close() }

    private fun fresh(provider: ActiveProvider? = null) =
        AgentSession(SavedSession(SessionInfo(UUID.randomUUID().toString(), "", project, System.currentTimeMillis()), provider = provider), client, host)

    private fun show(s: AgentSession) {
        // Sessions that rest are on disk; only the ones at work, or with changes to undo, stay in memory.
        live.values.removeAll { !it.running.value && it.changes.value.isEmpty() && it !== s }
        live[s.id] = s
        pickProvider(s)
        _current.value = s
    }

    private fun pickProvider(s: AgentSession) {
        val list = _providers.value
        val now = s.provider.value
        if (list.isEmpty() || s.running.value || now != null && list.any { it.id == now.id && (now.model in it.models || it.anyModel) }) return
        s.setProvider(list.first().let { ActiveProvider(it.id, it.models.first()) })
    }

    @Synchronized
    private fun refreshList() {
        val all = store.list().filter { it.id !in deleted }
        _sessions.value = all.filter { it.project == project } + if (project.isEmpty()) emptyList() else all.filter { it.project.isEmpty() }
    }
}
