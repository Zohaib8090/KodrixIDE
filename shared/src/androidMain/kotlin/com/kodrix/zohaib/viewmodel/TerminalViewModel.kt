package com.kodrix.zohaib.viewmodel

import android.app.Application
import android.util.Log
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import com.kodrix.zohaib.beta.BetaFlags
import com.kodrix.zohaib.bridge.PtyBridge
import com.kodrix.zohaib.bridge.ZipUtils
import com.kodrix.zohaib.model.TerminalInstance
import com.kodrix.zohaib.editor.OpenFiles
import com.kodrix.zohaib.files.ProjectFiles
import com.kodrix.zohaib.git.GitClient
import com.kodrix.zohaib.git.GitLogin
import com.kodrix.zohaib.git.GitOutput
import com.kodrix.zohaib.git.GitResult
import com.kodrix.zohaib.update.Releases
import com.kodrix.zohaib.lsp.CompletionAnswer
import com.kodrix.zohaib.lsp.LanguageServers
import com.kodrix.zohaib.lsp.TextPositions
import com.kodrix.zohaib.lsp.indentAfter
import com.kodrix.zohaib.lsp.insertCompletion
import com.kodrix.zohaib.lsp.matchingCompletions
import com.kodrix.zohaib.lsp.stillApplies
import com.kodrix.zohaib.lsp.wordStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableStateListOf
import com.kodrix.zohaib.service.KodrixService
import org.json.JSONObject
import org.json.JSONArray

data class ForwardedPort(val port: Int, val url: String, val process: Process, val pid: Long = -1L)

class TerminalViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("kodrix_settings", android.content.Context.MODE_PRIVATE)
    private val _instances = MutableStateFlow<List<TerminalInstance>>(emptyList())
    val instances = _instances.asStateFlow()

    /** Keeps Android from stopping the app while a terminal or the SSH server is in use. */
    fun manageBackgroundService() {
        val hasTerminals = _instances.value.isNotEmpty()
        // The SSH server has to keep answering while the app is in the background.
        if (hasTerminals || com.kodrix.zohaib.ssh.SshServerManager.isRunning) {
            KodrixService.start(getApplication())
        } else {
            KodrixService.stop(getApplication())
        }
    }
    private val _activeInstanceIndex = MutableStateFlow(0)
    val activeInstanceIndex = _activeInstanceIndex.asStateFlow()
    private val _isReady = MutableStateFlow(false)
    val isReady = _isReady.asStateFlow()
    private val _isCtrlActive = MutableStateFlow(false)
    val isCtrlActive = _isCtrlActive.asStateFlow()

    // ── Editor suggestions ────────────────────────────────────────────────────
    private val _completionItems = MutableStateFlow<List<com.kodrix.zohaib.lsp.CompletionItem>>(emptyList())
    val completionItems = _completionItems.asStateFlow()
    /** The server's last answer; typing on narrows it down without asking again. */
    private var completionAnswer: CompletionAnswer? = null
    private var completionJob: Job? = null

    private val aiManager = com.kodrix.zohaib.ai.AIBackendManager(application)
    val binaryManager = com.kodrix.zohaib.bridge.BinaryManager(application)
    // Declared early: the init blocks below start the terminal, which takes this lock
    // on a background thread while the rest of the constructor may still be running.
    private val terminalEnvLock = kotlinx.coroutines.sync.Mutex()

    val languageServers: LanguageServers by lazy {
        LanguageServers(
            app = application,
            scope = viewModelScope,
            binaries = binaryManager,
            projectDir = { _activeProject.value?.let { java.io.File(projectsRoot, it) } },
            showMessage = { showMessage(it) },
        )
    }

    /** A short message at the bottom of the screen. Safe to call from any thread. */
    fun showMessage(text: String, long: Boolean = true) {
        viewModelScope.launch(Dispatchers.Main) {
            android.widget.Toast.makeText(
                getApplication(), text,
                if (long) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val agentServerLauncher: com.kodrix.zohaib.agent.AgentServerLauncher by lazy {
        com.kodrix.zohaib.agent.AgentServerLauncher(application)
    }

    private val _isAgentMode = MutableStateFlow(false)
    val isAgentMode = _isAgentMode.asStateFlow()

    /** Agent mode starts the local agent server, which passes the agent's requests on to the AI provider. */
    fun toggleAgentMode(enabled: Boolean) {
        _isAgentMode.value = enabled
        viewModelScope.launch(Dispatchers.IO) {
            if (enabled) agentServerLauncher.start() else {
                autoAgent.stop()
                agentServerLauncher.stop()
            }
        }
    }

    val autoAgent: com.kodrix.zohaib.agent.AutoAgent by lazy {
        val http = com.kodrix.zohaib.agent.AiHttpClient(restartServer = {
            withContext(Dispatchers.IO) { agentServerLauncher.start() }
        })
        com.kodrix.zohaib.agent.AutoAgent(
            client = http,
            listProviders = http::listProviders,
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
            onProjectChanged = ::reloadAfterAgent,
        )
    }

    /** Points the agent at the open project. */
    fun openProjectInAgent(name: String?) {
        autoAgent.setProject(name?.let {
            com.kodrix.zohaib.agent.androidAgentProject(getApplication(), java.io.File(projectsRoot, it), ::editorProblems)
        })
    }

    /** Saves open edits first: the agent works with the files on disk. */
    fun sendToAgent(text: String) {
        viewModelScope.launch {
            val unsaved = _openTabs.value.filter { it.isModified }
            withContext(Dispatchers.IO) {
                unsaved.forEach { tab -> runCatching { tab.file.writeText(tab.text.text) } }
            }
            _openTabs.value = _openTabs.value.map { tab ->
                if (unsaved.any { it.file == tab.file && it.text.text == tab.text.text }) tab.copy(isModified = false) else tab
            }
            autoAgent.send(text)
        }
    }

    /** Shows the agent's work in the file tree and in open tabs. A tab with unsaved typing is left alone. */
    private fun reloadAfterAgent() {
        viewModelScope.launch {
            _activeProject.value?.let { name -> withContext(Dispatchers.IO) { refreshFileTree(java.io.File(projectsRoot, name)) } }
            refreshGitStatus()
            for (tab in _openTabs.value.filter { !it.isModified }) {
                val now = withContext(Dispatchers.IO) {
                    runCatching { tab.file.takeIf { it.isFile && it.length() < 2_000_000 }?.readText() }.getOrNull()
                } ?: continue
                if (now == tab.text.text) continue
                _openTabs.value = _openTabs.value.map {
                    if (it.file != tab.file || it.isModified) return@map it
                    val text = TextFieldValue(now, TextRange(minOf(it.text.selection.start, now.length)))
                    it.history.record(stepOf(it.text), stepOf(text)) // so Undo can take back the agent's change
                    it.copy(text = text)
                }
                languageServers.change(tab.file, now)
            }
        }
    }

    /** The errors in [file] after the agent changed it; null when no language server runs for it. */
    private suspend fun editorProblems(file: java.io.File): String? = withContext(Dispatchers.IO) {
        languageServers.check(file)?.filter { (it.severity ?: 1) == 1 }?.take(15)
            ?.joinToString("\n") { "line ${it.range.start.line + 1}: ${it.message}" }
    }

    /** Whether the local agent server is healthy. Polled by the IDEView. */
    val agentServerHealthy: MutableStateFlow<Boolean> = MutableStateFlow(false)

    private val _aiChatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val aiChatMessages = _aiChatMessages.asStateFlow()
    private val _isAiThinking = MutableStateFlow(false)
    val isAiThinking = _isAiThinking.asStateFlow()

    data class ChatMessage(val role: String, val content: String, val timestamp: Long = System.currentTimeMillis())

    data class ChatSession(
        val id: String = java.util.UUID.randomUUID().toString(),
        var title: String = "New Chat",
        val timestamp: Long = System.currentTimeMillis(),
        var messages: List<ChatMessage> = emptyList()
    )

    private val _chatSessions = MutableStateFlow<List<ChatSession>>(emptyList())
    val chatSessions = _chatSessions.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId = _activeSessionId.asStateFlow()

    private val _showThirdPartyDialog = MutableStateFlow(false)
    val showThirdPartyDialog = _showThirdPartyDialog.asStateFlow()

    private fun saveAiHistory() {
        try {
            val file = java.io.File(getApplication<Application>().filesDir, "ai_history_v2.json")
            val array = org.json.JSONArray()
            _chatSessions.value.forEach { session ->
                val sessionObj = org.json.JSONObject()
                sessionObj.put("id", session.id)
                sessionObj.put("title", session.title)
                sessionObj.put("timestamp", session.timestamp)
                val msgArray = org.json.JSONArray()
                session.messages.forEach { msg ->
                    val msgObj = org.json.JSONObject()
                    msgObj.put("role", msg.role)
                    msgObj.put("content", msg.content)
                    msgObj.put("timestamp", msg.timestamp)
                    msgArray.put(msgObj)
                }
                sessionObj.put("messages", msgArray)
                array.put(sessionObj)
            }
            file.writeText(array.toString())
        } catch (e: Exception) {
            android.util.Log.e("TerminalViewModel", "Failed to save AI history", e)
        }
    }

    private fun loadAiHistory() {
        try {
            val fileV2 = java.io.File(getApplication<Application>().filesDir, "ai_history_v2.json")
            if (fileV2.exists()) {
                val array = org.json.JSONArray(fileV2.readText())
                val list = mutableListOf<ChatSession>()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val msgArray = obj.getJSONArray("messages")
                    val msgs = mutableListOf<ChatMessage>()
                    for (j in 0 until msgArray.length()) {
                        val msgObj = msgArray.getJSONObject(j)
                        msgs.add(ChatMessage(
                            role = msgObj.getString("role"),
                            content = msgObj.getString("content"),
                            timestamp = msgObj.optLong("timestamp", System.currentTimeMillis())
                        ))
                    }
                    list.add(ChatSession(
                        id = obj.getString("id"),
                        title = obj.getString("title"),
                        timestamp = obj.getLong("timestamp"),
                        messages = msgs
                    ))
                }
                _chatSessions.value = list
                
                if (list.isNotEmpty()) {
                    val latest = list.maxByOrNull { it.timestamp }
                    if (latest != null) {
                        _activeSessionId.value = latest.id
                        _aiChatMessages.value = latest.messages
                    }
                } else {
                    createNewSession()
                }
            } else {
                // Try migrating old ai_history.json
                val fileV1 = java.io.File(getApplication<Application>().filesDir, "ai_history.json")
                if (fileV1.exists()) {
                    val array = org.json.JSONArray(fileV1.readText())
                    val msgs = mutableListOf<ChatMessage>()
                    for (i in 0 until array.length()) {
                        val obj = array.getJSONObject(i)
                        msgs.add(ChatMessage(
                            role = obj.getString("role"),
                            content = obj.getString("content"),
                            timestamp = obj.optLong("timestamp", System.currentTimeMillis())
                        ))
                    }
                    if (msgs.isNotEmpty()) {
                        val session = ChatSession(
                            title = msgs.firstOrNull { it.role == "user" }?.content?.take(30)?.replace("\n", " ") ?: "Migrated Chat",
                            messages = msgs
                        )
                        _chatSessions.value = listOf(session)
                        _activeSessionId.value = session.id
                        _aiChatMessages.value = msgs
                        saveAiHistory()
                    } else {
                        createNewSession()
                    }
                    fileV1.delete()
                } else {
                    createNewSession()
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("TerminalViewModel", "Failed to load AI history", e)
            createNewSession()
        }
    }

    fun createNewSession() {
        val newSession = ChatSession()
        _chatSessions.value = _chatSessions.value + newSession
        _activeSessionId.value = newSession.id
        _aiChatMessages.value = emptyList()
        saveAiHistory()
        aiManager.resetChat()
    }

    fun switchSession(sessionId: String) {
        val session = _chatSessions.value.find { it.id == sessionId }
        if (session != null) {
            _activeSessionId.value = sessionId
            _aiChatMessages.value = session.messages
            aiManager.resetChat()
        }
    }

    fun clearAiChat() {
        createNewSession()
    }

    fun deleteChatSession(sessionId: String) {
        val updatedSessions = _chatSessions.value.filter { it.id != sessionId }
        _chatSessions.value = updatedSessions
        
        // If we deleted the active session, switch to the most recent one or create a new one
        if (_activeSessionId.value == sessionId) {
            if (updatedSessions.isNotEmpty()) {
                val latest = updatedSessions.maxByOrNull { it.timestamp }
                latest?.let { switchSession(it.id) }
            } else {
                createNewSession()
            }
        }
        saveAiHistory()
    }
    
    private fun updateActiveSession(messages: List<ChatMessage>) {
        val currentId = _activeSessionId.value ?: return
        val updatedSessions = _chatSessions.value.map {
            if (it.id == currentId) {
                var newTitle = it.title
                if (it.title == "New Chat" && messages.isNotEmpty()) {
                    val firstUser = messages.firstOrNull { m -> m.role == "user" }
                    if (firstUser != null) {
                        newTitle = firstUser.content.take(30).replace("\n", " ") + "..."
                    }
                }
                it.copy(messages = messages, title = newTitle)
            } else it
        }
        _chatSessions.value = updatedSessions
        saveAiHistory()
    }

    init {
        loadAiHistory()
        
        
        // Show third-party dialog on first run
        if (!prefs.getBoolean("third_party_accepted", false)) {
            _showThirdPartyDialog.value = true
        }
        
        // AI Status Notifications (Custom User Messages)
        viewModelScope.launch {
            aiManager.status.collect { status ->
                val message = when {
                    status.contains("Native Launch") -> "Starting AI system..."
                    status.contains("Ready") -> "AI system started"
                    status.contains("Error") -> "Failed to start"
                    else -> null
                }
                if (message != null) {
                    android.widget.Toast.makeText(application, message, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun acceptThirdPartyServices() {
        prefs.edit().putBoolean("third_party_accepted", true).apply()
        _showThirdPartyDialog.value = false
    }

    fun sendAiMessage(prompt: String, attachedFileName: String? = null, attachedFileContent: String? = null, attachedFileUri: android.net.Uri? = null) {
        val fullPrompt = if (attachedFileName != null && attachedFileContent != null) {
            "Context from $attachedFileName:\n```\n$attachedFileContent\n```\n\n$prompt"
        } else if (attachedFileName != null && attachedFileUri != null) {
            "Attached image: $attachedFileName\n\n$prompt"
        } else prompt

        val userMsg = ChatMessage("user", prompt)
        _aiChatMessages.value = _aiChatMessages.value + userMsg
        updateActiveSession(_aiChatMessages.value)
        _isAiThinking.value = true

        viewModelScope.launch {
            val response = aiManager.ask(fullPrompt, attachedFileUri)
            _isAiThinking.value = false
            if (response == "NEEDS_LOGIN") {
                _aiChatMessages.value = _aiChatMessages.value + ChatMessage("assistant", "⚠️ Please log in to Gemini. I've opened the login window for you.")
                updateActiveSession(_aiChatMessages.value)
                val intent = android.content.Intent(getApplication(), com.kodrix.zohaib.ai.GeminiLoginActivity::class.java).apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                getApplication<Application>().startActivity(intent)
            } else if (response != null) {
                _aiChatMessages.value = _aiChatMessages.value + ChatMessage("assistant", response)
                updateActiveSession(_aiChatMessages.value)
            } else {
                _aiChatMessages.value = _aiChatMessages.value + ChatMessage("assistant", "❌ Error: Could not reach the AI engine.")
                updateActiveSession(_aiChatMessages.value)
            }
        }
    }

    private val _showLineNumbers = MutableStateFlow(prefs.getBoolean("show_line_numbers", true))
    val showLineNumbers = _showLineNumbers.asStateFlow()

    fun updateLineNumbers(show: Boolean) {
        _showLineNumbers.value = show
        prefs.edit().putBoolean("show_line_numbers", show).apply()
    }

    // ── Safe Mode (Emergency Rollback) ─────────────────────────────────────────
    private val _isSafeMode = MutableStateFlow(prefs.getBoolean("safe_mode", false))
    val isSafeMode = _isSafeMode.asStateFlow()

    /**
     * Enables or disables Safe Mode.
     *
     * Safe Mode routes the terminal's $PATH to usr/bin_safe/ — a static directory of
     * bundled-only wrappers that is NEVER touched by WrapperManager. This gives the user
     * a guaranteed recovery path if a downloaded runtime corrupts the dynamic wrappers.
     *
     * The flag is written as a physical file (filesDir/safe_mode) so PtyBridge can
     * read it with a shell `[ -f ... ]` check at terminal session startup — no JVM call needed.
     */
    fun setSafeMode(enabled: Boolean) {
        _isSafeMode.value = enabled
        prefs.edit().putBoolean("safe_mode", enabled).apply()
        val flagFile = java.io.File(getApplication<Application>().filesDir, "safe_mode")
        if (enabled) {
            flagFile.writeText("1")
        } else {
            flagFile.takeIf { it.exists() }?.delete()
        }
    }

    // ── Native Exec Bridge (Language Packs Phase 0 spike, experimental) ─────────
    //
    // Untested off-device LD_PRELOAD shim (documents/LANGUAGE_PACKS.md). Off by default.
    // Toggling writes/removes a flag file that PtyBridge's generated init.sh checks with
    // a shell `[ -f ... ]` at terminal session startup — same mechanism as Safe Mode above.
    private val _isExecBridgeEnabled = MutableStateFlow(prefs.getBoolean("exec_bridge_enabled", false))
    val isExecBridgeEnabled = _isExecBridgeEnabled.asStateFlow()

    fun setExecBridgeEnabled(enabled: Boolean) {
        _isExecBridgeEnabled.value = enabled
        prefs.edit().putBoolean("exec_bridge_enabled", enabled).apply()
        val flagFile = java.io.File(getApplication<Application>().filesDir, "exec_bridge_enabled")
        if (enabled) {
            flagFile.writeText("1")
        } else {
            flagFile.takeIf { it.exists() }?.delete()
        }
    }

    /** Full content of kodrix_exec.log, or a helpful placeholder if it doesn't exist yet. */
    fun readExecLog(): String {
        val logFile = java.io.File(getApplication<Application>().filesDir, "kodrix_exec.log")
        if (!logFile.exists()) {
            return "No log yet. Enable the bridge above, then open a new terminal tab " +
                "and run a command — even a plain \"ls\" — to generate the first line."
        }
        return try {
            logFile.readText().ifBlank { "Log file is empty." }
        } catch (e: Exception) {
            "Failed to read log: ${e.message}"
        }
    }

    fun clearExecLog() {
        java.io.File(getApplication<Application>().filesDir, "kodrix_exec.log")
            .takeIf { it.exists() }?.delete()
    }

    // ── Beta Mode ─────────────────────────────────────────────────────────────
    //
    // Unlocks features listed in BetaFlags.kt that are under active testing.
    // Off by default — users opt in from Settings → Developer → Beta Mode.

    private val _isBetaMode = MutableStateFlow(prefs.getBoolean("beta_mode", false))
    val isBetaMode = _isBetaMode.asStateFlow()

    /** The SSH server only runs while developer mode and its own switch are both on. */
    private fun syncSshServer(developerMode: Boolean) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            if (developerMode && com.kodrix.zohaib.ssh.SshServerManager.isEnabled(app)) {
                if (!com.kodrix.zohaib.ssh.SshServerManager.isRunning) com.kodrix.zohaib.ssh.SshServerManager.start(app)
            } else {
                com.kodrix.zohaib.ssh.SshServerManager.stop()
            }
        }
    }

    init {
        com.kodrix.zohaib.ssh.SshServerManager.cli = com.kodrix.zohaib.ssh.KodrixCli(binaryManager, languageServers::probe)
        syncSshServer(_isBetaMode.value)
    }

    /** Returns true if [flag] is enabled AND the user has turned on Beta Mode. */
    fun isBetaFeatureEnabled(flag: Boolean): Boolean = _isBetaMode.value && flag

    fun setBetaMode(enabled: Boolean) {
        _isBetaMode.value = enabled
        prefs.edit().putBoolean("beta_mode", enabled).apply()
        syncSshServer(enabled)
        android.util.Log.i("BetaMode", "Beta Mode ${if (enabled) "ENABLED" else "DISABLED"}")
    }

    /**
     * Pauses or resumes an installed runtime. Pausing also shuts down its language
     * server right away, so it stops using memory without restarting the app.
     */
    fun setRuntimePaused(tool: String, paused: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val extensions = binaryManager.extensionsOf(tool)
            binaryManager.setPaused(tool, paused)
            if (paused) languageServers.runtimePaused(tool, extensions) else languageServers.runtimeResumed(extensions)
        }
    }

    fun stopAllLsps() {
        languageServers.stopAll()
        clearCompletions()
    }

    /**
     * Keeps the suggestion list in step with the cursor. [typed] is the character that was just
     * typed, or null after anything else (moving the cursor, deleting, pasting).
     */
    private fun updateCompletions(file: java.io.File, text: String, cursor: Int, typed: Char?) {
        completionJob?.cancel()
        val answer = completionAnswer
        if (answer != null && stillApplies(answer, file.absolutePath, text, cursor)) {
            _completionItems.value = suggestionsFrom(answer, text, cursor)
        } else {
            clearCompletions()
        }
        if (typed == null) return
        val startsWord = typed.isLetter() || typed == '_' || typed == '$'
        if (!startsWord && !languageServers.isTrigger(file, typed)) return
        completionJob = viewModelScope.launch {
            delay(120) // wait for a pause in the typing
            val items = languageServers.complete(file, text, cursor)
            val newAnswer = CompletionAnswer(file.absolutePath, cursor, items)
            completionAnswer = newAnswer
            _completionItems.value = suggestionsFrom(newAnswer, text, cursor)
        }
    }

    private fun suggestionsFrom(answer: CompletionAnswer, text: String, cursor: Int): List<com.kodrix.zohaib.lsp.CompletionItem> {
        val typed = text.substring(wordStart(text, cursor), cursor)
        val fitting = matchingCompletions(answer.items, typed)
        // Nothing to offer once the only match is already written out.
        return if (fitting.singleOrNull()?.label == typed) emptyList() else fitting
    }

    fun clearCompletions() {
        completionJob?.cancel()
        completionAnswer = null
        _completionItems.value = emptyList()
    }

    fun toggleCtrl() { _isCtrlActive.value = !_isCtrlActive.value }
    fun setCtrl(active: Boolean) { _isCtrlActive.value = active }

    private val _isAltActive = MutableStateFlow(false)
    val isAltActive = _isAltActive.asStateFlow()
    fun toggleAlt() { _isAltActive.value = !_isAltActive.value }
    fun setAlt(active: Boolean) { _isAltActive.value = active }


    private val _setupStatus = MutableStateFlow("Initializing...")
    val setupStatus = _setupStatus.asStateFlow()

    private val _cloneProgress = MutableStateFlow(0)
    val cloneProgress = _cloneProgress.asStateFlow()



    private val gitHub = com.kodrix.zohaib.git.GitHubAccount(application).also { it.moveFrom(prefs) }
    private val _githubUser = MutableStateFlow(gitHub.user)
    val githubUser = _githubUser.asStateFlow()

    private val _signIn = MutableStateFlow<com.kodrix.zohaib.git.GitHubAccount.SignIn?>(null)
    /** Set while the GitHub sign-in is on screen. */
    val signIn = _signIn.asStateFlow()
    private var signInJob: Job? = null

    // Emits the one-time code when gh auth device flow is detected in terminal output
    private val _ghDeviceCode = MutableStateFlow<String?>(null)
    val ghDeviceCode = _ghDeviceCode.asStateFlow()
    private val GH_CODE_REGEX = Regex("""First copy your one-time code: ([A-Z0-9]{4}-[A-Z0-9]{4})""")
    private var lastDetectedGhCode: String? = null

    fun handleGhDeviceCode(code: String) {
        val context = getApplication<Application>().applicationContext
        // 1. Copy the code to clipboard
        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("GitHub Code", code))
        // 2. Open the device activation page in the system browser
        val intent = android.content.Intent(
            android.content.Intent.ACTION_VIEW,
            android.net.Uri.parse("https://github.com/login/device")
        ).apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(intent)
        // 3. Clear the event after handling so UI doesn't re-trigger
        _ghDeviceCode.value = null
    }

    fun loginGithub() {
        signInJob?.cancel()
        signInJob = viewModelScope.launch {
            gitHub.signIn { _signIn.value = it }?.let { signedIn(it) }
        }
    }

    /** For people who prefer a personal access token to the code sign-in. */
    fun loginWithToken(token: String) {
        signInJob?.cancel()
        signInJob = viewModelScope.launch {
            _signIn.value = com.kodrix.zohaib.git.GitHubAccount.SignIn.Starting
            try {
                signedIn(gitHub.useToken(token))
            } catch (e: java.io.IOException) {
                _signIn.value = com.kodrix.zohaib.git.GitHubAccount.SignIn.Failed(e.message ?: "GitHub could not be reached.")
            }
        }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        _signIn.value = null
    }

    /** Copies the code and opens GitHub's page for it. */
    fun openSignInPage(code: String, address: String) {
        copyToClipboard("GitHub code", code)
        openExternalBrowser(address)
    }

    fun copyText(label: String, text: String) {
        copyToClipboard(label, text)
        showMessage("Copied", long = false)
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = getApplication<Application>().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
    }

    private fun signedIn(profile: com.kodrix.zohaib.git.GitHubAccount.Profile) {
        _signIn.value = null
        _githubUser.value = profile.login
        showMessage("Signed in to GitHub as ${profile.login}. New terminals use this account too.")
        viewModelScope.launch(Dispatchers.IO) {
            // Commits should carry the person's name, unless they chose another one before.
            val name = git(projectsRoot).run("config", "--global", "user.name").output.trim()
            if (name.isEmpty() || name == PtyBridge.DEFAULT_GIT_NAME) {
                git(projectsRoot).run("config", "--global", "user.name", profile.name)
                git(projectsRoot).run("config", "--global", "user.email", profile.email)
            }
        }
    }

    fun logoutGithub() {
        gitHub.signOut()
        _githubUser.value = null
    }

    private val _fontSize = MutableStateFlow(prefs.getInt("font_size", 12))
    val fontSize = _fontSize.asStateFlow()

    private val _editorFontSize = MutableStateFlow(prefs.getInt("editor_font_size", 14))
    val editorFontSize = _editorFontSize.asStateFlow()
    private val _zoom = MutableStateFlow(prefs.getFloat("ui_scale", 1.0f))
    /** The interface size from Settings. IDEView applies it once, to everything on screen. */
    val zoom = _zoom.asStateFlow()
    /** For panels that still multiply their own sizes: always 1, or they would be scaled twice. */
    val uiScale = MutableStateFlow(1.0f).asStateFlow()
    private val _panelHeight = MutableStateFlow(250.dp)
    val panelHeight = _panelHeight.asStateFlow()

    private val _isPanelVisible = MutableStateFlow(true)
    val isPanelVisible = _isPanelVisible.asStateFlow()
    private val _autoScroll = MutableStateFlow(true)
    val autoScroll = _autoScroll.asStateFlow()

    // ── Project Management ────────────────────────────────────────────────────
    val projectsRoot get() = java.io.File(getApplication<Application>().filesDir, "projects")
    private val _projects = MutableStateFlow<List<String>>(emptyList())
    val projects = _projects.asStateFlow()
    private val _activeProject = MutableStateFlow<String?>(prefs.getString("active_project", null))
    val activeProject = _activeProject.asStateFlow()
    private val _sidebarOpen = MutableStateFlow(false)
    val sidebarOpen = _sidebarOpen.asStateFlow()

    /** Counts files shown on request, so the side panel can get out of the way on a phone. */
    private val _openedFiles = MutableStateFlow(0)
    val openedFiles = _openedFiles.asStateFlow()
    private val _fileTree = MutableStateFlow<Map<String, List<java.io.File>>>(emptyMap())
    val fileTree = _fileTree.asStateFlow()
    private val _expandedDirs = MutableStateFlow<Set<String>>(emptySet())
    val expandedDirs = _expandedDirs.asStateFlow()

    enum class SidebarMode { PROJECTS, EXPLORER, SEARCH, GIT, MARKETPLACE, RUN, SETTINGS, AI }
    private val _sidebarMode = MutableStateFlow(SidebarMode.EXPLORER)
    val sidebarMode = _sidebarMode.asStateFlow()

    private val _npmResults = MutableStateFlow<List<NpmPackage>>(emptyList())
    val npmResults = _npmResults.asStateFlow()

    private val _isNpmSearching = MutableStateFlow(false)
    val isNpmSearching = _isNpmSearching.asStateFlow()
    private val _searchQuery = MutableStateFlow("")
    val searchQuery = _searchQuery.asStateFlow()

    fun openExternalBrowser(url: String) {
        try {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            getApplication<Application>().startActivity(intent)
        } catch (e: Exception) {
            Log.e("Kodrix", "Failed to open external browser", e)
        }
    }

    private val _logcatOutput = MutableStateFlow<List<String>>(emptyList())
    val logcatOutput = _logcatOutput.asStateFlow()

    /** What pages in the built-in browser write to their console. */
    data class ConsoleLine(val level: Int, val text: String)
    private val _browserConsole = MutableStateFlow<List<ConsoleLine>>(emptyList())
    val browserConsole = _browserConsole.asStateFlow()

    fun addConsoleLine(level: Int, text: String) = _browserConsole.update { (it + ConsoleLine(level, text)).takeLast(500) }

    fun clearBrowserConsole() { _browserConsole.value = emptyList() }

    private val _logcatFilter = MutableStateFlow("")
    val logcatFilter = _logcatFilter.asStateFlow()

    data class UpdateInfo(val version: String, val downloadUrl: String, val releaseNotes: String)
    private val _availableUpdate = MutableStateFlow<UpdateInfo?>(null)
    val availableUpdate = _availableUpdate.asStateFlow()

    fun updateLogcatFilter(query: String) {
        _logcatFilter.value = query
    }

    private val _isLogsPaused = MutableStateFlow(false)
    val isLogsPaused = _isLogsPaused.asStateFlow()

    fun toggleLogsPause() {
        _isLogsPaused.value = !_isLogsPaused.value
    }

    init {
        refreshProjects()
        checkUpdate()
    }

    /** [askedFor] is true when the person pressed the button, so they always get an answer. */
    fun checkUpdate(askedFor: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            var connection: java.net.HttpURLConnection? = null
            try {
                connection = java.net.URL("https://api.github.com/repos/Zohaib8090/KodrixIDE/releases/latest")
                    .openConnection() as java.net.HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                connection.setRequestProperty("User-Agent", "Kodrix-IDE-App")
                if (connection.responseCode != 200) throw java.io.IOException("GitHub answered with code ${connection.responseCode}")
                val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                val tag = json.getString("tag_name")
                if (!Releases.isNewer(tag, appVersion)) {
                    if (askedFor) showMessage("Kodrix $appVersion is the newest version.")
                    return@launch
                }
                val list = json.getJSONArray("assets")
                val assets = (0 until list.length()).map { list.getJSONObject(it) }
                    .map { Releases.Asset(it.getString("name"), it.getString("browser_download_url")) }
                _availableUpdate.value = UpdateInfo(
                    version = tag.removePrefix("v"),
                    // The release page is the way out when there is no APK for this phone.
                    downloadUrl = Releases.pickApk(assets, android.os.Build.SUPPORTED_ABIS.toList())?.url ?: json.getString("html_url"),
                    releaseNotes = json.optString("body").ifBlank { "No release notes." }
                )
            } catch (e: Exception) {
                Log.w("Kodrix", "Update check failed: ${e.message}")
                if (askedFor) showMessage("Could not check for updates: ${e.message}")
            } finally {
                connection?.disconnect()
            }
        }
    }

    val appVersion: String
        get() = getApplication<Application>().let { it.packageManager.getPackageInfo(it.packageName, 0).versionName.orEmpty() }

    fun dismissUpdate() { _availableUpdate.value = null }

    private var logcatJob: Job? = null
    private var logcatProcess: Process? = null

    /** Reads the app's log while the Log tab is open. */
    fun setLogVisible(visible: Boolean) {
        if (!visible) {
            logcatJob?.cancel()
            logcatProcess?.destroy()
            logcatProcess = null
            return
        }
        if (logcatJob?.isActive == true) return
        logcatJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val process = ProcessBuilder("logcat", "-v", "time", "-T", "300").redirectErrorStream(true).start()
                logcatProcess = process
                val lines = ArrayDeque<String>()
                process.inputStream.bufferedReader().use { reader ->
                    while (isActive) {
                        val line = reader.readLine() ?: break
                        // Firebase is noisy, and a key has no place on screen.
                        if (line.contains("Firebase", ignoreCase = true)) continue
                        lines.addLast(line.replace(API_KEY, "[hidden key]"))
                        while (lines.size > 1000) lines.removeFirst()
                        // Hand over a whole burst at once instead of redrawing for every line.
                        if (!_isLogsPaused.value && !reader.ready()) _logcatOutput.value = lines.toList()
                    }
                }
            } catch (e: java.io.IOException) {
                if (isActive) _logcatOutput.value = listOf("The log can't be read: ${e.message}")
            }
        }
    }

    fun clearLog() { _logcatOutput.value = emptyList() }

    fun setSidebarMode(mode: SidebarMode) {
        if (_sidebarMode.value == mode && _sidebarOpen.value) {
            _sidebarOpen.value = false
            return
        }
        _sidebarMode.value = mode
        _sidebarOpen.value = true
        if (mode == SidebarMode.PROJECTS) refreshProjects()
        if (mode == SidebarMode.RUN) refreshRunTargets()
        if (mode == SidebarMode.EXPLORER) _activeProject.value?.let { refreshFileTree(java.io.File(projectsRoot, it)) }
        if (mode == SidebarMode.GIT) refreshGitStatus()
        if (mode == SidebarMode.AI) aiManager.startEngine()
    }

    private val _gitBranch = MutableStateFlow("main")
    val gitBranch = _gitBranch.asStateFlow()
    private val _gitChanges = MutableStateFlow<List<GitChange>>(emptyList())
    val gitChanges = _gitChanges.asStateFlow()
    private val _gitLog = MutableStateFlow<List<GitCommit>>(emptyList())
    val gitLog = _gitLog.asStateFlow()
    private val _gitBranches = MutableStateFlow<List<String>>(emptyList())
    val gitBranches = _gitBranches.asStateFlow()
    private val _gitRemoteUrl = MutableStateFlow<String?>(null)
    val gitRemoteUrl = _gitRemoteUrl.asStateFlow()
    private val _activeTunnels = MutableStateFlow<List<ForwardedPort>>(emptyList())
    val activeTunnels = _activeTunnels.asStateFlow()

    fun startTunnel(port: Int) {
        if (_activeTunnels.value.any { it.port == port }) return
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val nativeLibPath = context.applicationInfo.nativeLibraryDir
            val filesDir = context.filesDir.absolutePath
            val boreBin = "$nativeLibPath/libbore.so"
            val logFile = java.io.File(filesDir, "tunnel.log")
            val env = arrayOf(
                "HOME=$filesDir",
                "LD_LIBRARY_PATH=$filesDir/lib"
            )
            try {
                logFile.writeText("--- Bore Tunnel Starting ---\n")

                // Use ProcessBuilder to launch bore in its own process group so that
                // calling destroy() on this process does NOT send signals to the app.
                val pb = ProcessBuilder(boreBin, "local", port.toString(), "--to", "bore.pub")
                pb.environment().apply {
                    put("HOME", filesDir)
                    put("LD_LIBRARY_PATH", "$filesDir/lib")
                }
                pb.redirectErrorStream(false) // keep stdout and stderr separate
                val process = pb.start()

                // Capture the PID so we can kill only this bore process later.
                // Process.pid() is only available in Java 9+ (API 26+), so use reflection for safety.
                val pid: Long = try {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        val pidMethod = process.javaClass.getDeclaredMethod("pid")
                        pidMethod.isAccessible = true
                        (pidMethod.invoke(process) as? Long) ?: -1L
                    } else {
                        -1L
                    }
                } catch (e: Exception) {
                    Log.w("CodeOSS-Bore", "Could not get bore PID: ${e.message}")
                    -1L
                }

                val newTunnel = ForwardedPort(port, "Starting...", process, pid)
                _activeTunnels.value = _activeTunnels.value + newTunnel

                // Read stdout to detect the tunnel URL
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        val reader = process.inputStream.bufferedReader()
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            val l = line ?: continue
                            Log.d("CodeOSS-Bore", l)
                            logFile.appendText("OUT: $l\n")
                            if (l.contains("listening at ")) {
                                val remotePort = l.substringAfter("listening at ").trim().substringAfter(":")
                                val url = "http://bore.pub:$remotePort"
                                _activeTunnels.value = _activeTunnels.value.map {
                                    if (it.port == port) it.copy(url = url) else it
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.d("CodeOSS-Bore", "stdout closed for port $port")
                    }
                }

                // Read stderr to surface errors
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        val errReader = process.errorStream.bufferedReader()
                        var errLine: String?
                        while (errReader.readLine().also { errLine = it } != null) {
                            val l = errLine ?: continue
                            Log.e("CodeOSS-Bore", "ERR: $l")
                            logFile.appendText("ERR: $l\n")
                            if (l.contains("error") || l.contains("failed")) {
                                _activeTunnels.value = _activeTunnels.value.map {
                                    if (it.port == port && it.url == "Starting...") it.copy(url = "Error: ${l.take(50)}") else it
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.d("CodeOSS-Bore", "stderr closed for port $port")
                    }
                }

                // Watch for unexpected process exit and clean up UI state
                viewModelScope.launch(Dispatchers.IO) {
                    val exitCode = process.waitFor()
                    Log.d("CodeOSS-Bore", "Bore exited for port $port with code $exitCode")
                    _activeTunnels.value = _activeTunnels.value.filter { it.port != port }
                }

            } catch (e: Exception) {
                Log.e("Kodrix", "Bore failed for port $port", e)
                _activeTunnels.value = _activeTunnels.value.map {
                    if (it.port == port) it.copy(url = "Error: ${e.message}") else it
                }
            }
        }
    }

    fun stopTunnel(port: Int) {
        val tunnel = _activeTunnels.value.find { it.port == port } ?: return
        // Remove from UI immediately so the user sees it gone right away
        _activeTunnels.value = _activeTunnels.value.filter { it.port != port }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && tunnel.pid > 0) {
                    // Kill only the specific bore PID — does NOT affect the app's process group
                    Runtime.getRuntime().exec(arrayOf("/system/bin/kill", "-9", tunnel.pid.toString())).waitFor()
                    Log.d("Kodrix", "Killed bore PID=${tunnel.pid} for port $port")
                } else {
                    // Fallback for older APIs: destroy the process handle directly
                    // This is generally safe since ProcessBuilder gives us an isolated handle
                    tunnel.process.destroy()
                }
            } catch (e: Exception) {
                Log.e("Kodrix", "Failed to stop tunnel for port $port", e)
            }
        }
    }

    private fun git(folder: java.io.File, login: GitLogin? = null): GitClient {
        val app = getApplication<Application>()
        val files = app.filesDir.path
        val native = app.applicationInfo.nativeLibraryDir
        return GitClient(
            program = "$native/libgit_bin.so",
            folder = folder,
            environment = mapOf(
                "HOME" to files,
                "TMPDIR" to "$files/tmp",
                "PATH" to "$files/usr/bin:/system/bin:/system/xbin",
                "LD_LIBRARY_PATH" to "$files/lib",
                "GIT_EXEC_PATH" to "$files/usr/bin",
                "GIT_TEMPLATE_DIR" to "$files/git_templates",
                "GIT_CONFIG_NOSYSTEM" to "1",
                "GIT_CONFIG_GLOBAL" to "$files/usr/etc/gitconfig",
                "GIT_SSL_CAINFO" to "$files/usr/etc/cacert.pem",
            ),
            login = login ?: gitHub.token?.let { GitLogin("https://github.com", gitHub.user.orEmpty().ifEmpty { "x-access-token" }, it) },
        )
    }

    private fun projectGit(): GitClient? = _activeProject.value?.let { git(java.io.File(projectsRoot, it)) }

    private val gitLock = kotlinx.coroutines.sync.Mutex()
    private val _gitBusy = MutableStateFlow<String?>(null)
    /** What git is doing right now, for the Source Control panel. */
    val gitBusy = _gitBusy.asStateFlow()
    private val _isGitRepository = MutableStateFlow(false)
    val isGitRepository = _isGitRepository.asStateFlow()

    /** One git action at a time, with its result on screen when it fails. */
    private fun gitAction(doing: String, failed: String, done: String? = null, changesFiles: Boolean = false, action: (GitClient) -> GitResult) {
        viewModelScope.launch(Dispatchers.IO) {
            val client = projectGit() ?: return@launch
            gitLock.withLock {
                _gitBusy.value = doing
                val result = try { action(client) } finally { _gitBusy.value = null }
                if (!result.ok) showMessage("$failed: ${result.summary}") else if (done != null) showMessage(done, long = false)
            }
            refreshGitStatus()
            if (changesFiles) reloadChangedFiles()
        }
    }

    fun refreshGitStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val client = projectGit()
            val inside = client?.run("rev-parse", "--is-inside-work-tree")?.output?.trim() == "true"
            _isGitRepository.value = inside
            if (client == null || !inside) {
                _gitChanges.value = emptyList()
                _gitLog.value = emptyList()
                _gitBranches.value = emptyList()
                _gitBranch.value = ""
                _gitRemoteUrl.value = null
                return@launch
            }
            // symbolic-ref also knows the branch of a new repository without commits.
            _gitBranch.value = client.run("symbolic-ref", "--short", "-q", "HEAD").output.trim()
                .ifEmpty { client.run("rev-parse", "--short", "HEAD").output.trim() }
            _gitChanges.value = GitOutput.status(client.run("status", "--porcelain", "-z", "-uall").output)
                .map { GitChange(it.path, it.status, it.staged) }
            _gitBranches.value = GitOutput.branches(client.run("branch", "-a", "--format=%(refname)").output)
            _gitLog.value = GitOutput.log(client.run("log", GitOutput.LOG_FORMAT, "--max-count=30").output)
                .map { GitCommit(it.hash, it.message, it.author, it.date) }
            _gitRemoteUrl.value = client.run("remote", "get-url", "origin").output.trim().ifEmpty { null }
        }
    }

    /** Shows what git changed on disk in the open tabs, but never over someone's unsaved work. */
    private suspend fun reloadChangedFiles() {
        _activeProject.value?.let { refreshFileTree(java.io.File(projectsRoot, it)) }
        for (tab in _openTabs.value.filter { !it.isModified }) {
            val text = try {
                if (tab.file.exists()) readTextUpTo(tab.file, MAX_EDITOR_FILE_BYTES) else null
            } catch (_: Exception) { null } ?: continue
            if (text == tab.text.text) continue
            withContext(Dispatchers.Main) {
                val index = tabIndexOf(tab.file)
                val current = _openTabs.value.getOrNull(index)
                if (current != null && !current.isModified) {
                    replaceTab(index, current.copy(text = TextFieldValue(text, TextRange(current.text.selection.end.coerceAtMost(text.length)))))
                    languageServers.change(tab.file, text)
                }
            }
        }
    }

    fun gitInit() = gitAction("Creating the repository", "Could not create the repository") { it.run("init", "-b", "main") }

    fun gitStage(path: String) = gitAction("Staging", "Could not stage $path") { it.run("add", "-A", "--", path) }

    fun gitStageAll() = gitAction("Staging", "Could not stage the changes") { it.run("add", "-A") }

    fun gitUnstage(path: String) = gitAction("Unstaging", "Could not unstage $path") {
        // A new repository has no HEAD to go back to.
        if (it.run("rev-parse", "-q", "--verify", "HEAD").ok) it.run("reset", "-q", "HEAD", "--", path)
        else it.run("rm", "--cached", "-r", "-q", "--", path)
    }

    fun gitDiscard(change: GitChange) = gitAction("Discarding", "Could not discard ${change.path}", changesFiles = true) {
        if (change.status == "?") it.run("clean", "-f", "-d", "--", change.path) else it.run("checkout", "--", change.path)
    }

    /** Commits what is staged, or everything when nothing is. */
    fun gitCommit(message: String, onDone: () -> Unit) = gitAction("Committing", "Nothing was committed", "Committed") { client ->
        if (_gitChanges.value.none { it.isStaged }) client.run("add", "-A")
        client.run("commit", "-m", message).also { if (it.ok) viewModelScope.launch(Dispatchers.Main) { onDone() } }
    }

    fun gitPush() = gitAction("Pushing", "Push failed", "Pushed") { client ->
        val hasUpstream = client.run("rev-parse", "--abbrev-ref", "@{upstream}").ok
        // The first push of a new branch also has to say where it goes.
        if (hasUpstream) client.run("push") else client.run("push", "--set-upstream", "origin", "HEAD")
    }

    fun gitFetch() = gitAction("Fetching", "Fetch failed", "Up to date with the remote") { it.run("fetch", "--prune") }

    fun gitPull() = gitAction("Pulling", "Pull failed", "Pulled", changesFiles = true) { it.run("pull", "--no-rebase") }

    /** git carries uncommitted changes along, and refuses when that would overwrite something. */
    fun gitCheckout(branch: String) =
        gitAction("Switching to $branch", "Could not switch to $branch", "On branch $branch", changesFiles = true) { it.run("checkout", branch) }

    fun gitCreateBranch(name: String) =
        gitAction("Creating $name", "Could not create $name", "On branch $name") { it.run("checkout", "-b", name) }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    private val _clipboardFile = MutableStateFlow<java.io.File?>(null)
    val clipboardFile = _clipboardFile.asStateFlow()
    private val _isCutMode = MutableStateFlow(false)
    val isCutMode = _isCutMode.asStateFlow()

    data class EditorTab(
        val file: java.io.File,
        val text: TextFieldValue,
        val isModified: Boolean = false,
        val history: com.kodrix.zohaib.editor.EditHistory = com.kodrix.zohaib.editor.EditHistory(),
        /** Goes up when the editor should scroll to the cursor, as when a search result is opened. */
        val reveal: Int = 0
    )

    private val _openTabs = MutableStateFlow<List<EditorTab>>(emptyList())
    val openTabs = _openTabs.asStateFlow()
    private val _activeTabIndices = MutableStateFlow<Map<Int, Int>>(mapOf(0 to -1))
    val activeTabIndices = _activeTabIndices.asStateFlow()
    private val _focusedViewportId = MutableStateFlow(0)
    val focusedViewportId = _focusedViewportId.asStateFlow()
    private val _browserUrl = MutableStateFlow("")
    val browserUrl = _browserUrl.asStateFlow()

    private val _browserOpen = MutableStateFlow(false)
    /** The built-in browser takes the editor's place while it is open. */
    val browserOpen = _browserOpen.asStateFlow()

    fun openInBrowser(url: String) {
        _browserUrl.value = url
        _browserOpen.value = true
        _sidebarOpen.value = false
    }

    fun toggleBrowser() {
        _browserOpen.value = !_browserOpen.value
        _sidebarOpen.value = false
    }

    /** A way to start the project, offered in the Run panel. */
    data class RunTarget(val label: String, val detail: String, val command: String)

    private val _runTargets = MutableStateFlow<List<RunTarget>>(emptyList())
    val runTargets = _runTargets.asStateFlow()

    /** The open file, when Kodrix knows how to run it, then the scripts in package.json. */
    fun refreshRunTargets() {
        val project = _activeProject.value?.let { java.io.File(projectsRoot, it) }
        val open = _openTabs.value.getOrNull(_activeTabIndices.value[_focusedViewportId.value] ?: -1)?.file
        viewModelScope.launch(Dispatchers.IO) {
            val targets = mutableListOf<RunTarget>()
            val program = when (open?.extension?.lowercase()) {
                "js", "mjs", "cjs" -> "node"
                "py" -> "python3"
                "sh", "bash" -> "sh"
                "rb" -> "ruby"
                "php" -> "php"
                "lua" -> "lua"
                "go" -> "go run"
                else -> null
            }
            if (open != null && program != null) {
                targets += RunTarget(open.name, "The open file, with $program", "$program ${ProjectFiles.shellQuote(open.path)}")
            }
            val packageJson = project?.let { java.io.File(it, "package.json") }
            if (packageJson?.isFile == true) {
                try {
                    val json = JSONObject(packageJson.readText())
                    if (!java.io.File(project, "node_modules").exists() && (json.has("dependencies") || json.has("devDependencies"))) {
                        targets += RunTarget("npm install", "Downloads the packages this project needs", "npm install")
                    }
                    json.optJSONObject("scripts")?.let { scripts ->
                        scripts.keys().forEach { name ->
                            targets += RunTarget(name, scripts.getString(name), "npm run ${ProjectFiles.shellQuote(name)}")
                        }
                    }
                } catch (e: org.json.JSONException) {
                    showMessage("package.json has a mistake: ${e.message}")
                }
            }
            _runTargets.value = targets
        }
    }

    fun run(target: RunTarget) = runInTerminal(target.command)

    /** Types [command] into the active terminal, from the project's folder. */
    fun runInTerminal(command: String) {
        val folder = _activeProject.value?.let { java.io.File(projectsRoot, it) } ?: projectsRoot
        val terminal = _instances.value.getOrNull(_activeInstanceIndex.value)
        if (terminal == null) {
            showMessage("The terminal is still starting. Try again in a moment.")
            return
        }
        showBottomTab(BottomTab.TERMINAL)
        terminal.sendInput("cd ${ProjectFiles.shellQuote(folder.path)} && $command\r")
    }

    /** Ctrl+C in the active terminal. */
    fun stopRunning() {
        _instances.value.getOrNull(_activeInstanceIndex.value)?.sendInput("\u0003")
    }

    fun closeBrowser() {
        _browserOpen.value = false
    }

    fun updateFocusedViewport(id: Int) {
        _focusedViewportId.value = id
    }

    private val _previewFile = MutableStateFlow<java.io.File?>(null)
    val previewFile = _previewFile.asStateFlow()

    fun previewFile(file: java.io.File) {
        _previewFile.value = file
    }

    fun closePreview() {
        _previewFile.value = null
    }

    fun refreshProjects() {
        projectsRoot.mkdirs()
        _projects.value = (projectsRoot.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.map { it.name }?.sorted() ?: emptyList())
        val current = _activeProject.value
        if (current != null && !java.io.File(projectsRoot, current).exists()) {
            _activeProject.value = null
            prefs.edit().remove("active_project").apply()
        }
    }

    fun toggleSidebar() {
        _sidebarOpen.value = !_sidebarOpen.value
        if (_sidebarOpen.value) {
            refreshProjects()
            _activeProject.value?.let { refreshFileTree(java.io.File(projectsRoot, it)) }
        }
    }

    fun openProject(name: String) {
        val projDir = java.io.File(projectsRoot, name)
        if (_activeProject.value != name) {
            // Language servers belong to one project folder; the open file starts a new one.
            languageServers.stopAll()
            _expandedDirs.value = emptySet()
        }
        _activeProject.value = name
        prefs.edit().putString("active_project", name).apply()
        refreshFileTree(projDir)
        _instances.value.forEach { it.sendInput("cd ${ProjectFiles.shellQuote(projDir.path)}\r") }
        _activeTabIndices.value.values.mapNotNull { _openTabs.value.getOrNull(it) }
            .forEach { languageServers.open(it.file, it.text.text) }
        refreshGitStatus()
    }

    fun openFile(file: java.io.File, targetViewportId: Int? = null, line: Int? = null) {
        if (file.isDirectory) return
        _browserOpen.value = false
        val vid = targetViewportId ?: _focusedViewportId.value
        val existingIndex = tabIndexOf(file)
        if (existingIndex != -1) {
            switchTab(vid, existingIndex)
            _openedFiles.value++
            if (line != null) moveCursorToLine(existingIndex, line)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val content = readTextUpTo(file, MAX_EDITOR_FILE_BYTES)
                if (content == null) {
                    val limitMb = MAX_EDITOR_FILE_BYTES / (1024 * 1024)
                    showOpenFileError("${file.name} is too big to open in the editor (limit $limitMb MB)")
                    return@launch
                }
                if (content.contains('\u0000')) {
                    showOpenFileError("${file.name} is not a text file")
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    // Tapping twice while a file loads must not open it twice.
                    if (tabIndexOf(file) == -1) {
                        _openTabs.value = _openTabs.value + EditorTab(file, TextFieldValue(content, TextRange(0)))
                    }
                    val index = tabIndexOf(file)
                    switchTab(vid, index)
                    _openedFiles.value++
                    if (line != null) moveCursorToLine(index, line)
                }
            } catch (e: Exception) {
                Log.e("Kodrix", "Failed to read file", e)
                showOpenFileError("Could not open ${file.name}: ${e.message}")
            } catch (e: OutOfMemoryError) {
                Log.e("Kodrix", "Not enough memory to open ${file.name}", e)
                showOpenFileError("Not enough memory to open ${file.name}")
            }
        }
    }

    private val openFilesStore get() = java.io.File(getApplication<Application>().filesDir, "open_files.json")

    /** Remembers the open files and unsaved text. Called when the app leaves the screen, after which Android may stop it. */
    fun keepOpenFiles() {
        if (!openFilesRestored) return
        val open = OpenFiles(
            _openTabs.value.map { OpenFiles.Entry(it.file.absolutePath, it.text.selection.start, if (it.isModified) it.text.text else null) },
            _activeTabIndices.value[_focusedViewportId.value] ?: -1
        )
        try { open.writeTo(openFilesStore) } catch (e: Exception) { Log.e("Kodrix", "Could not keep the open files", e) }
    }

    @Volatile private var openFilesRestored = false

    private fun restoreOpenFiles() = viewModelScope.launch(Dispatchers.IO) {
        val kept = OpenFiles.readFrom(openFilesStore)
        val tabs = kept.files.mapNotNull { entry ->
            val file = java.io.File(entry.path)
            // A draft comes back even when its file is gone.
            val text = entry.draft ?: try { if (file.isFile) readTextUpTo(file, MAX_EDITOR_FILE_BYTES) else null } catch (_: Exception) { null }
            text?.let { EditorTab(file, TextFieldValue(it, TextRange(entry.cursor.coerceIn(0, it.length))), isModified = entry.draft != null) }
        }
        withContext(Dispatchers.Main) {
            if (_openTabs.value.isEmpty() && tabs.isNotEmpty()) {
                _openTabs.value = tabs
                val active = kept.files.getOrNull(kept.active)?.path
                switchTab(0, tabs.indexOfFirst { it.file.path == active }.coerceAtLeast(0))
            }
            openFilesRestored = true
        }
    }

    private fun tabIndexOf(file: java.io.File) = _openTabs.value.indexOfFirst { it.file.absolutePath == file.absolutePath }

    /** [line] counts from 1. */
    private fun moveCursorToLine(tabIndex: Int, line: Int) {
        _openTabs.value = _openTabs.value.mapIndexed { i, tab ->
            if (i != tabIndex) tab
            else tab.copy(
                text = tab.text.copy(selection = TextRange(TextPositions(tab.text.text).offsetAt(line - 1, 0))),
                reveal = tab.reveal + 1
            )
        }
    }

    private suspend fun showOpenFileError(message: String) = withContext(Dispatchers.Main) {
        android.widget.Toast.makeText(getApplication(), message, android.widget.Toast.LENGTH_LONG).show()
    }

    fun switchTab(viewportId: Int, tabIndex: Int) {
        val current = _activeTabIndices.value.toMutableMap()
        current[viewportId] = tabIndex
        _activeTabIndices.value = current
        clearCompletions()
        _openTabs.value.getOrNull(tabIndex)?.let { languageServers.open(it.file, it.text.text) }
    }

    private val _tabToClose = MutableStateFlow<EditorTab?>(null)
    /** A tab with unsaved changes the user asked to close; the editor asks what to do with it. */
    val tabToClose = _tabToClose.asStateFlow()

    /** Closes a tab, but asks first when that would lose changes. */
    fun requestCloseTab(index: Int) {
        val tab = _openTabs.value.getOrNull(index) ?: return
        if (tab.isModified) _tabToClose.value = tab else closeTab(index)
    }

    fun answerCloseTab(save: Boolean?) {
        val tab = _tabToClose.value ?: return
        _tabToClose.value = null
        when (save) {
            null -> Unit
            true -> saveTab(tab.file) { closeTab(tabIndexOf(tab.file)) }
            false -> closeTab(tabIndexOf(tab.file))
        }
    }

    /** Closes the tabs of everything inside [path], for example after deleting a folder. */
    private fun closeTabsUnder(path: java.io.File) {
        while (true) {
            val index = _openTabs.value.indexOfFirst { it.file.startsWith(path) }
            if (index == -1) return
            closeTab(index)
        }
    }

    fun closeTab(index: Int) {
        val currentTabs = _openTabs.value.toMutableList()
        if (index in currentTabs.indices) {
            languageServers.close(currentTabs[index].file)
            currentTabs.removeAt(index)
            _openTabs.value = currentTabs
            val currentIndices = _activeTabIndices.value.toMutableMap()
            currentIndices.forEach { (vid, tid) ->
                when {
                    tid == index -> {
                        currentIndices[vid] = if (currentTabs.isEmpty()) -1 else (tid - 1).coerceAtLeast(0)
                    }
                    tid > index -> {
                        currentIndices[vid] = tid - 1
                    }
                }
            }
            _activeTabIndices.value = currentIndices
            clearCompletions()
        }
    }

    fun splitViewport(sourceId: Int, horizontal: Boolean = true) {
        val newId = (_activeTabIndices.value.keys.maxOrNull() ?: 0) + 1
        val sourceTab = _activeTabIndices.value[sourceId] ?: -1
        val current = _activeTabIndices.value.toMutableMap()
        current[newId] = sourceTab
        _activeTabIndices.value = current
    }

    fun removeViewport(id: Int) {
        if (_activeTabIndices.value.size > 1) {
            val current = _activeTabIndices.value.toMutableMap()
            current.remove(id)
            _activeTabIndices.value = current
        }
    }

    fun updateEditorText(viewportId: Int, value: TextFieldValue) {
        val tabIndex = _activeTabIndices.value[viewportId] ?: return
        val tab = _openTabs.value.getOrNull(tabIndex) ?: return
        val oldText = tab.text.text
        val cursor = value.selection.end
        val typed = if (value.text.length == oldText.length + 1 && value.selection.collapsed) value.text.getOrNull(cursor - 1) else null

        var newValue = value
        if (typed == '\n') {
            val lineStart = value.text.lastIndexOf('\n', cursor - 2) + 1
            val indent = indentAfter(value.text.substring(lineStart, cursor - 1), tab.file.extension)
            newValue = value.copy(
                text = value.text.substring(0, cursor) + indent + value.text.substring(cursor),
                selection = TextRange(cursor + indent.length)
            )
        }
        val changed = newValue.text != oldText
        if (changed) tab.history.record(stepOf(tab.text), stepOf(newValue))
        replaceTab(tabIndex, tab.copy(text = newValue, isModified = tab.isModified || changed))
        if (changed) languageServers.change(tab.file, newValue.text)
        updateCompletions(tab.file, newValue.text, newValue.selection.end, typed.takeIf { changed })
    }

    private fun stepOf(value: TextFieldValue) = com.kodrix.zohaib.editor.EditHistory.Step(value.text, value.selection.end)

    fun undo(viewportId: Int) = stepThroughHistory(viewportId) { tab -> tab.history.undo(stepOf(tab.text)) }

    fun redo(viewportId: Int) = stepThroughHistory(viewportId) { tab -> tab.history.redo(stepOf(tab.text)) }

    private fun stepThroughHistory(viewportId: Int, step: (EditorTab) -> com.kodrix.zohaib.editor.EditHistory.Step?) {
        val index = _activeTabIndices.value[viewportId] ?: return
        val tab = _openTabs.value.getOrNull(index) ?: return
        val to = step(tab) ?: return
        replaceTab(index, tab.copy(text = TextFieldValue(to.text, TextRange(to.cursor)), isModified = true))
        clearCompletions()
        languageServers.change(tab.file, to.text)
    }

    private fun replaceTab(index: Int, tab: EditorTab) {
        _openTabs.value = _openTabs.value.toMutableList().also { it[index] = tab }
    }

    fun applyCompletion(viewportId: Int, item: com.kodrix.zohaib.lsp.CompletionItem) {
        val tabIndex = _activeTabIndices.value[viewportId] ?: return
        val tab = _openTabs.value.getOrNull(tabIndex) ?: return
        val cursor = tab.text.selection.end
        val askedAt = completionAnswer?.offset ?: cursor
        val (text, newCursor) = insertCompletion(tab.text.text, cursor, item, askedAt)
        val newValue = TextFieldValue(text, TextRange(newCursor))
        tab.history.record(stepOf(tab.text), stepOf(newValue))
        replaceTab(tabIndex, tab.copy(text = newValue, isModified = true))
        clearCompletions()
        languageServers.change(tab.file, text)
    }

    /** Puts [text] at the cursor, for the symbol keys above the keyboard. */
    fun insertInEditor(viewportId: Int, text: String) {
        val tab = _openTabs.value.getOrNull(_activeTabIndices.value[viewportId] ?: return) ?: return
        val selection = tab.text.selection
        updateEditorText(
            viewportId,
            TextFieldValue(
                tab.text.text.replaceRange(selection.min, selection.max, text),
                TextRange(selection.min + text.length)
            )
        )
    }

    fun saveCurrentFile(viewportId: Int) {
        val tab = _openTabs.value.getOrNull(_activeTabIndices.value[viewportId] ?: return) ?: return
        saveTab(tab.file) { showMessage("Saved ${tab.file.name}", long = false) }
    }

    private fun saveTab(file: java.io.File, afterwards: () -> Unit = {}) {
        val text = _openTabs.value.getOrNull(tabIndexOf(file))?.text?.text ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                file.parentFile?.mkdirs()
                file.writeText(text)
            } catch (e: Exception) {
                Log.e("Kodrix", "Failed to save file", e)
                showMessage("${file.name} was not saved: ${e.message}")
                return@launch
            }
            withContext(Dispatchers.Main) {
                // Tabs may have moved or changed while the file was being written.
                val index = tabIndexOf(file)
                val tab = _openTabs.value.getOrNull(index)
                if (tab != null && tab.text.text == text) replaceTab(index, tab.copy(isModified = false))
                languageServers.saved(file)
                afterwards()
            }
            refreshGitStatus()
        }
    }

    /** Returns what is wrong with [name], or null after creating and opening the project. */
    fun createProject(name: String): String? {
        val trimmed = name.trim().replace(' ', '-')
        ProjectFiles.problemWithName(trimmed)?.let { return it }
        if (java.io.File(projectsRoot, trimmed).exists()) return "$trimmed already exists"
        try {
            ProjectFiles.createFolder(projectsRoot, trimmed)
        } catch (e: java.io.IOException) {
            return e.message
        }
        refreshProjects()
        openProject(trimmed)
        return null
    }

    fun deleteProject(name: String) {
        val folder = java.io.File(projectsRoot, name)
        closeTabsUnder(folder)
        if (_activeProject.value == name) {
            _activeProject.value = null
            prefs.edit().remove("active_project").apply()
            languageServers.stopAll()
            _fileTree.value = emptyMap()
            // A shell whose folder is gone can't run anything.
            _instances.value.forEach { it.sendInput("cd ${ProjectFiles.shellQuote(projectsRoot.path)}\r") }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                ProjectFiles.delete(folder)
            } catch (e: java.io.IOException) {
                showMessage("$name was not fully deleted: ${e.message}")
            }
            refreshProjects()
            refreshGitStatus()
        }
    }

    private val CLONE_NOTIF_ID = 1002 // 1001 is the background service
    private val CLONE_CHANNEL_ID = "kodrix_clone"
    private var lastCloneNotifTime = 0L

    private fun updateCloneNotification(progress: Int, title: String) {
        val context = getApplication<android.app.Application>()
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = android.app.NotificationChannel(CLONE_CHANNEL_ID, "Git Clone", android.app.NotificationManager.IMPORTANCE_LOW)
            manager.createNotificationChannel(channel)
        }
        
        if (progress < 0) {
            manager.cancel(CLONE_NOTIF_ID)
            return
        }

        val now = System.currentTimeMillis()
        if (progress in 0..99 && now - lastCloneNotifTime < 500) return
        lastCloneNotifTime = now

        val builder = androidx.core.app.NotificationCompat.Builder(context, CLONE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (progress >= 100) "Clone finished" else "Cloning a project")
            .setContentText(title)
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)

        if (progress >= 100) {
            builder.setProgress(0, 0, false)
            builder.setOngoing(false)
            builder.setAutoCancel(true)
        } else {
            builder.setProgress(100, progress, false)
            builder.setOngoing(true)
        }
            
        manager.notify(CLONE_NOTIF_ID, builder.build())
    }

    private val _cloneStatus = MutableStateFlow<String?>(null)
    /** Set while a repository is being cloned. */
    val cloneStatus = _cloneStatus.asStateFlow()

    /** Returns what is wrong with the input, or null once the clone has started. */
    fun cloneProject(url: String, name: String, user: String, token: String): String? {
        // The address people copy for SSH works over https as well.
        val address = url.trim().replace(Regex("^(?:ssh://)?git@([^:/]+)[:/]"), "https://$1/")
        val server = GitClient.serverOf(address) ?: return "Use an address that starts with https://"
        val folder = name.trim().ifEmpty { GitClient.nameOf(address) }.replace(' ', '-')
        ProjectFiles.problemWithName(folder)?.let { return it }
        val projDir = java.io.File(projectsRoot, folder)
        if (projDir.exists()) return "$folder already exists"
        if (_cloneStatus.value != null) return "Another clone is still running"

        _cloneProgress.value = 0
        _cloneStatus.value = "Connecting to ${server.removePrefix("https://")}"
        viewModelScope.launch(Dispatchers.IO) {
            try {
                prepareTerminalEnvironment()
                projectsRoot.mkdirs()
                val login = if (token.isBlank()) null else GitLogin(server, user.trim().ifEmpty { "x-access-token" }, token.trim())
                val result = git(projectsRoot, login).run("clone", "--progress", address, projDir.path, onProgress = { line ->
                    GitOutput.clonePercent(line)?.let { percent ->
                        _cloneProgress.value = percent
                        _cloneStatus.value = "Cloning $folder: $percent%"
                        updateCloneNotification(percent.coerceAtMost(99), folder)
                    }
                })
                if (result.ok) {
                    withContext(Dispatchers.Main) {
                        refreshProjects()
                        openProject(folder)
                    }
                    updateCloneNotification(100, folder)
                } else {
                    ProjectFiles.delete(projDir)
                    updateCloneNotification(-1, "")
                    val private = result.error.contains("could not read Username") || result.error.contains("Authentication failed")
                    showMessage(
                        if (private) "Clone failed: the repository is private or does not exist. Sign in to GitHub in Source Control, or add a token."
                        else "Clone failed: ${result.summary}"
                    )
                }
            } catch (e: Exception) {
                Log.e("Kodrix", "Clone failed", e)
                updateCloneNotification(-1, "")
                showMessage("Clone failed: ${e.message}")
            } finally {
                _cloneStatus.value = null
                _cloneProgress.value = 0
            }
        }
        return null
    }

    /** Lists the project folder and the folders that are open in the explorer. */
    fun refreshFileTree(root: java.io.File) {
        viewModelScope.launch(Dispatchers.IO) {
            val open = _expandedDirs.value.map { java.io.File(it) }.filter { it.startsWith(root) && it.isDirectory }
            _fileTree.value = (listOf(root) + open).associate { it.absolutePath to ProjectFiles.children(it) }
        }
    }

    fun toggleDir(path: String) {
        if (path in _expandedDirs.value) {
            _expandedDirs.value = _expandedDirs.value - path
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val children = ProjectFiles.children(java.io.File(path))
            _fileTree.update { it + (path to children) }
            _expandedDirs.update { it + path }
        }
    }

    /** Runs a change to the project's files, shows why when it fails, and refreshes the explorer. */
    private fun changeFiles(failed: String, change: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                change()
            } catch (e: Exception) {
                Log.w("Kodrix", failed, e)
                showMessage("$failed: ${e.message}")
            }
            _activeProject.value?.let { refreshFileTree(java.io.File(projectsRoot, it)) }
            refreshGitStatus()
        }
    }

    fun createFile(parent: java.io.File, name: String) = changeFiles("The file was not created") {
        val file = ProjectFiles.createFile(parent, name.trim())
        _expandedDirs.update { it + parent.absolutePath }
        withContext(Dispatchers.Main) { openFile(file) }
    }

    fun createFolder(parent: java.io.File, name: String) = changeFiles("The folder was not created") {
        ProjectFiles.createFolder(parent, name.trim())
        _expandedDirs.update { it + parent.absolutePath }
    }

    fun renameFile(file: java.io.File, newName: String) = changeFiles("${file.name} was not renamed") {
        val renamed = ProjectFiles.rename(file, newName.trim())
        withContext(Dispatchers.Main) { fileMoved(file, renamed) }
    }

    /** Points open tabs and folders at the new place of a file, or of a folder around them. */
    private fun fileMoved(from: java.io.File, to: java.io.File) {
        fun moved(file: java.io.File) = if (file == from) to else java.io.File(to, file.relativeTo(from).path)
        _openTabs.value.filter { it.file.startsWith(from) }.forEach { languageServers.close(it.file) }
        _openTabs.value = _openTabs.value.map { if (it.file.startsWith(from)) it.copy(file = moved(it.file)) else it }
        _openTabs.value.filter { it.file.startsWith(to) }.forEach { languageServers.open(it.file, it.text.text) }
        _expandedDirs.value = _expandedDirs.value.map { java.io.File(it) }
            .map { if (it.startsWith(from)) moved(it) else it }.map { it.absolutePath }.toSet()
    }

    fun deleteFile(file: java.io.File) = changeFiles("${file.name} was not deleted") {
        ProjectFiles.delete(file)
        withContext(Dispatchers.Main) { closeTabsUnder(file) }
    }

    fun setClipboard(file: java.io.File, cut: Boolean) {
        _clipboardFile.value = file
        _isCutMode.value = cut
    }

    fun pasteFile(targetDir: java.io.File) {
        val source = _clipboardFile.value ?: return
        val cut = _isCutMode.value
        changeFiles("${source.name} was not pasted") {
            if (cut) {
                val moved = ProjectFiles.moveInto(source, targetDir)
                _clipboardFile.value = null
                withContext(Dispatchers.Main) { fileMoved(source, moved) }
            } else {
                ProjectFiles.copyInto(source, targetDir)
            }
            _expandedDirs.update { it + targetDir.absolutePath }
        }
    }

    fun openInTerminal(file: java.io.File) {
        val dir = if (file.isDirectory) file else file.parentFile ?: return
        showBottomTab(BottomTab.TERMINAL)
        _instances.value.getOrNull(_activeInstanceIndex.value)?.sendInput("cd ${ProjectFiles.shellQuote(dir.path)}\r")
    }

    init {
        // Show the editor straight away. Everything that touches the disk or starts
        // processes (terminal environment, command wrappers, file tree) runs in the
        // background; the terminal panel fills in when its shell is ready.
        _isReady.value = true
        refreshProjects()
        val current = _activeProject.value
        if (current != null) {
            refreshFileTree(java.io.File(projectsRoot, current))
            refreshGitStatus()
        }
        restoreOpenFiles()
        addNewTerminal()
    }

    /** Prepares files/bin, usr/bin and the runtime wrappers the shell relies on. */
    private suspend fun prepareTerminalEnvironment() = withContext(Dispatchers.IO) {
        terminalEnvLock.withLock {
            val context = getApplication<android.app.Application>().applicationContext
            binaryManager.prepare()
            com.kodrix.zohaib.bridge.PtyBridge().setupEnvironment(context)
        }
    }

    fun addNewTerminal() {
        viewModelScope.launch {
            _setupStatus.value = "Preparing terminal…"
            try {
                prepareTerminalEnvironment()
            } catch (e: Exception) {
                Log.e("Kodrix", "Terminal environment setup failed", e)
            }
            // TerminalSession needs the main thread (it creates a Handler).
            startTerminalSession()
        }
    }

    // ── FIXED: Multi-terminal fix using instanceHolder pattern ────────────────
    private fun startTerminalSession() {
        val nextId = (_instances.value.maxByOrNull { it.id }?.id ?: 0) + 1
        val projDir = _activeProject.value?.let { java.io.File(projectsRoot, it) }
        // With no project open, start in the projects folder: "/" isn't readable by apps
        // on Android, so `ls` there fails with "Permission denied".
        val cwd = (projDir ?: projectsRoot.apply { mkdirs() }).absolutePath

        // Use holder so the client callback can reference the instance
        var instanceHolder: TerminalInstance? = null

        val client = object : com.termux.terminal.TerminalSessionClient {
            override fun onTextChanged(changedSession: com.termux.terminal.TerminalSession) {
                instanceHolder?.boundView?.postInvalidate()
                // Detect gh device auth one-time code in terminal output
                val screenText = changedSession.emulator?.screen?.transcriptText ?: return
                val match = GH_CODE_REGEX.find(screenText)
                if (match != null) {
                    val code = match.groupValues[1]
                    if (code != lastDetectedGhCode) {
                        lastDetectedGhCode = code
                        _ghDeviceCode.value = code
                    }
                }
            }
            override fun onTitleChanged(changedSession: com.termux.terminal.TerminalSession) {}
            override fun onSessionFinished(finishedSession: com.termux.terminal.TerminalSession) {}
            override fun onCopyTextToClipboard(session: com.termux.terminal.TerminalSession, text: String) {}
            override fun onPasteTextFromClipboard(session: com.termux.terminal.TerminalSession) {}
            override fun onBell(session: com.termux.terminal.TerminalSession) {}
            override fun onColorsChanged(session: com.termux.terminal.TerminalSession) {}
            override fun onTerminalCursorStateChange(state: Boolean) {}
            override fun getTerminalCursorStyle(): Int { return com.termux.terminal.TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK }
            override fun logError(tag: String, message: String) {}
            override fun logWarn(tag: String, message: String) {}
            override fun logInfo(tag: String, message: String) {}
            override fun logDebug(tag: String, message: String) {}
            override fun logVerbose(tag: String, message: String) {}
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {}
            override fun logStackTrace(tag: String, e: Exception) {}
        }

        val context = getApplication<android.app.Application>().applicationContext

        val binDir = context.filesDir.absolutePath
        val nativeLibPath = context.applicationInfo.nativeLibraryDir
        val libLinksDir = java.io.File(context.filesDir, "lib").absolutePath

        // Downloaded runtimes (a newer Node, Rust, …) are reached only through their
        // usr/bin wrappers, which start them the way Android allows. Their raw bin/ dirs
        // must not be on PATH: exec'ing those files directly is blocked.
        val newPath = "$binDir/usr/bin:$binDir/bin:$binDir/usr/git-exec:/system/bin:/system/xbin:/vendor/bin"
        val envPath = "$binDir/init.sh"

        val envList = mutableListOf(
            "PATH=$newPath",
            "TERM=xterm-256color",
            "HOME=$cwd",
            "APP_FILES_DIR=$binDir",
            "APP_LIB_DIR=$libLinksDir",
            "GIT_EXEC_PATH=$nativeLibPath",
            "ENV=$envPath"
        )
        envList.add("LD_LIBRARY_PATH=$libLinksDir")
        gitHub.token?.let {
            envList.add("KODRIX_GH_USER=${gitHub.user.orEmpty()}")
            envList.add("KODRIX_GH_TOKEN=$it")
        }

        val env = envList.toTypedArray()

        val instance = TerminalInstance(nextId, "sh", cwd, arrayOf("-i", "-l"), env, client)
        instanceHolder = instance // Link holder to instance

        _instances.value = _instances.value + instance
        _activeInstanceIndex.value = _instances.value.size - 1
        _setupStatus.value = "Starting Shell $nextId..."
        _isReady.value = true
        manageBackgroundService()
    }

    fun switchTerminal(index: Int) { _activeInstanceIndex.value = index }

    fun removeTerminal(index: Int) {
        if (_instances.value.size > 1) {
            val newList = _instances.value.toMutableList()
            val removed = newList.removeAt(index)
            try { removed.session.finishIfRunning() } catch (_: Exception) {}
            removed.boundView = null
            _instances.value = newList
            _activeInstanceIndex.value = (_activeInstanceIndex.value).coerceAtMost(newList.size - 1)
            manageBackgroundService()
        }
    }

    fun sendInput(data: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _instances.value.getOrNull(_activeInstanceIndex.value)?.sendInput(data)
        }
    }

    fun sendSpecialKey(key: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val activeInstance = _instances.value.getOrNull(_activeInstanceIndex.value)
            activeInstance?.let { instance ->
                val code = when (key) {
                    "ESC" -> "\u001b"
                    "UP" -> "\u001b[A"
                    "DOWN" -> "\u001b[B"
                    "RIGHT" -> "\u001b[C"
                    "LEFT" -> "\u001b[D"
                    "HOME" -> "\u001b[1~"
                    "END" -> "\u001b[4~"
                    "PGUP" -> "\u001b[5~"
                    "PGDN" -> "\u001b[6~"
                    "TAB" -> "\t"
                    else -> key
                }
                instance.sendInput(code)
            }
        }
    }


    fun updateFontSize(delta: Int) {
        _fontSize.value = (_fontSize.value + delta).coerceIn(8, 30)
        prefs.edit().putInt("font_size", _fontSize.value).apply()
    }

    fun updateEditorFontSize(delta: Int) {
        _editorFontSize.value = (_editorFontSize.value + delta).coerceIn(8, 40)
        prefs.edit().putInt("editor_font_size", _editorFontSize.value).apply()
    }

    fun updateUIScale(delta: Float) {
        _zoom.value = (Math.round((_zoom.value + delta) * 20) / 20f).coerceIn(0.7f, 1.5f)
        prefs.edit().putFloat("ui_scale", _zoom.value).apply()
    }

    fun updatePanelHeight(delta: Dp) { _panelHeight.value = (_panelHeight.value + delta).coerceIn(100.dp, 500.dp) }
    enum class BottomTab(val title: String) { TERMINAL("Terminal"), PROBLEMS("Problems"), CONSOLE("Console"), PORTS("Ports"), LOG("App log") }
    private val _bottomTab = MutableStateFlow(BottomTab.TERMINAL)
    val bottomTab = _bottomTab.asStateFlow()

    fun showBottomTab(tab: BottomTab) {
        _bottomTab.value = tab
        _isPanelVisible.value = true
    }

    fun togglePanel(visible: Boolean) { _isPanelVisible.value = visible }
    fun toggleSidebar(visible: Boolean) { _sidebarOpen.value = visible }

    fun toggleAutoScroll() { _autoScroll.value = !_autoScroll.value }

    fun importProjectZip(uri: android.net.Uri) = changeFiles("The project was not imported") {
        val context = getApplication<Application>()
        val zip = java.io.File.createTempFile("import", ".zip", context.cacheDir)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("the file can't be opened")
            input.use { source -> zip.outputStream().use { source.copyTo(it) } }
            projectsRoot.mkdirs()
            val name = ZipUtils.importProject(zip, projectsRoot, displayName(uri).orEmpty().removeSuffix(".zip"))
            withContext(Dispatchers.Main) {
                refreshProjects()
                openProject(name)
            }
            showMessage("Imported $name", long = false)
        } finally {
            zip.delete()
        }
    }

    private fun displayName(uri: android.net.Uri): String? = try {
        getApplication<Application>().contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    fun exportProjectZip(projectName: String, uri: android.net.Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val output = getApplication<Application>().contentResolver.openOutputStream(uri) ?: throw java.io.IOException("the file can't be written")
                output.use { ZipUtils.zipDirectory(java.io.File(projectsRoot, projectName), it) }
                showMessage("Exported $projectName", long = false)
            } catch (e: Exception) {
                Log.e("Kodrix", "Export failed", e)
                showMessage("$projectName was not exported: ${e.message}")
            }
        }
    }

    fun importFile(targetDir: java.io.File, uri: android.net.Uri) = changeFiles("The file was not added") {
        // The name comes from another app, so it is treated like typed input.
        val wanted = displayName(uri)?.substringAfterLast('/')?.takeIf { ProjectFiles.problemWithName(it) == null } ?: "file"
        val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: throw java.io.IOException("the file can't be opened")
        val target = java.io.File(targetDir, ProjectFiles.freeName(targetDir, wanted))
        input.use { source -> target.outputStream().use { source.copyTo(it) } }
        _expandedDirs.update { it + targetDir.absolutePath }
        showMessage("Added ${target.name}", long = false)
    }

    fun exportFile(file: java.io.File, uri: android.net.Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val output = getApplication<Application>().contentResolver.openOutputStream(uri) ?: throw java.io.IOException("the file can't be written")
                output.use { target -> file.inputStream().use { it.copyTo(target) } }
                showMessage("Saved a copy of ${file.name}", long = false)
            } catch (e: Exception) {
                Log.e("Kodrix", "File export failed", e)
                showMessage("${file.name} was not saved: ${e.message}")
            }
        }
    }

    fun copyTerminalLogs(index: Int) {
        _instances.value.getOrNull(index)?.let { copyText("Terminal output", it.getAllOutput()) }
    }

    fun searchNpm(query: String) {
        if (query.isEmpty()) {
            _npmResults.value = emptyList()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _isNpmSearching.value = true
            var connection: java.net.HttpURLConnection? = null
            try {
                val url = java.net.URL("https://registry.npmjs.org/-/v1/search?text=${java.net.URLEncoder.encode(query, "UTF-8")}&size=20")
                val conn = url.openConnection() as java.net.HttpURLConnection
                connection = conn
                conn.setRequestProperty("User-Agent", "Kodrix-IDE-App")
                if (conn.responseCode == 200) {
                    val response = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(response)
                    val objects = json.getJSONArray("objects")
                    val results = mutableListOf<NpmPackage>()
                    for (i in 0 until objects.length()) {
                        val pkg = objects.getJSONObject(i).getJSONObject("package")
                        results.add(NpmPackage(
                            name = pkg.getString("name"),
                            version = pkg.getString("version"),
                            description = pkg.optString("description", "No description"),
                            author = pkg.optJSONObject("author")?.optString("name") ?: pkg.optString("publisher", "Unknown"),
                            date = pkg.optString("date", "")
                        ))
                    }
                    _npmResults.value = results
                }
            } catch (e: Exception) {
                Log.e("Kodrix", "NPM Search failed", e)
            } finally {
                connection?.disconnect()
                _isNpmSearching.value = false
            }
        }
    }

    fun installNpmPackage(packageName: String) {
        if (_activeProject.value == null) {
            showMessage("Open a project first: packages are added to it.")
            return
        }
        _sidebarOpen.value = false
        runInTerminal("npm install ${ProjectFiles.shellQuote(packageName)}")
    }

    // ── First-run welcome ─────────────────────────────────────────────────────
    // Shown once. It lists what works with no downloads and points at
    // Marketplace → Runtimes for everything else (nothing is installed from here).
    private val _showWelcome = MutableStateFlow(!prefs.getBoolean("welcome_seen_v2", false))
    val showWelcome = _showWelcome.asStateFlow()

    fun dismissWelcome() {
        prefs.edit().putBoolean("welcome_seen_v2", true).apply()
        _showWelcome.value = false
    }

    /** Set when something asks the Marketplace to open on its Runtimes tab. */
    private val _openRuntimesTab = MutableStateFlow(false)
    val openRuntimesTab = _openRuntimesTab.asStateFlow()
    fun consumeOpenRuntimesTab() { _openRuntimesTab.value = false }

    fun openRuntimesMarketplace() {
        _openRuntimesTab.value = true
        _sidebarMode.value = SidebarMode.MARKETPLACE
        _sidebarOpen.value = true
    }

    override fun onCleared() {
        super.onCleared()
        aiManager.stopEngine()
        languageServers.stopAll()
        autoAgent.clear()
        agentServerLauncher.stop()
        // Stop foreground service
        KodrixService.stop(getApplication())

        // Destroy logcat process
        logcatProcess?.destroy()
        logcatProcess = null
        // Destroy all terminal sessions
        _instances.value.forEach { instance ->
            try { instance.session.finishIfRunning() } catch (_: Exception) {}
        }
        // Destroy all tunnel processes
        _activeTunnels.value.forEach { tunnel ->
            try { tunnel.process.destroy() } catch (_: Exception) {}
        }
        _activeTunnels.value = emptyList()
    }

    private companion object {
        val API_KEY = Regex("AIza[0-9A-Za-z_-]{35}")
    }
}
