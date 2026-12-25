package com.kodrix.zohaib.agent

import android.content.Context
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.kodrix.zohaib.bridge.BinaryManager
import com.kodrix.zohaib.ssh.KodrixCli
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.PrintStream

/** Gives the agent this app: its projects, terminal, packages and browser. */
class AndroidAgentHost(
    private val context: Context,
    override val scope: CoroutineScope,
    private val projectsRoot: File,
    private val binaries: BinaryManager,
    private val claudeCode: AndroidClaudeCode,
    private val editorProblems: suspend (File) -> String?,
    private val terminalText: () -> String?,
    private val showPage: (String) -> Unit,
    private val onChanged: () -> Unit,
) : AgentHost {
    override val scratch = File(context.filesDir, "agent/scratch")

    override fun open(project: String): AgentProject? = folder(project)?.takeIf { it.isDirectory }?.let { androidAgentProject(context, it, editorProblems) }

    override fun create(project: String): AgentProject {
        val dir = folder(project) ?: throw ToolError("A project name can hold letters, digits, dots, dashes and underscores.")
        if (!dir.mkdirs()) throw ToolError("The project $project couldn't be created.")
        onChanged()
        return androidAgentProject(context, dir, editorProblems)
    }

    /** A name only, never a path. */
    private fun folder(name: String): File? =
        if (name.isBlank() || name.startsWith(".") || name.any { it == '/' || it == '\\' || it.isISOControl() }) null else File(projectsRoot, name)

    override fun cli(id: String): CliAgent? = claudeCode.agent.takeIf { it.id == id }

    override fun changed() = onChanged()

    override val app = object : KodrixApp {
        override fun environment(): String {
            val installed = binaries.availableVersions.value.filter { it.isInstalled || it.source == "bundled" }
            return installed.groupBy { it.tool }.entries.joinToString("\n") { (tool, list) ->
                "- $tool ${(list.firstOrNull { it.isActive } ?: list.first()).version}"
            }.ifEmpty { "- node, npm and git, built into the app" }
        }

        override fun projectNames() = projectsRoot.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }.map { it.name }.sorted()

        override suspend fun packages(action: String, name: String, version: String, onOutput: (String) -> Unit): String = withContext(Dispatchers.IO) {
            if (action != "list" && name.isEmpty()) throw ToolError("Pass the name.")
            suspend fun cli(vararg args: String): Pair<Int, String> {
                val bytes = ByteArrayOutputStream()
                val both = object : OutputStream() {
                    override fun write(b: Int) = bytes.write(b)
                    override fun write(b: ByteArray, off: Int, len: Int) { bytes.write(b, off, len); onOutput(String(b, off, len)) }
                }
                val code = KodrixCli(binaries) { _, _ -> emptyList() }.run(args.filter { it.isNotEmpty() }, PrintStream(both, true, "UTF-8"))
                return code to bytes.toString("UTF-8").trim()
            }
            val (code, text) = when (action) {
                "list" -> cli("list")
                "search" -> cli("search", name)
                // A language first, with its editor support; then any other package.
                "install" -> cli("install", name, version).let { r -> if (r.first != 0 && "No installable version" in r.second) cli("package", name) else r }
                "use", "remove" -> cli(action, name, version)
                else -> throw ToolError("action is one of list, search, install, use and remove.")
            }
            if (code != 0) throw ToolError(text.ifEmpty { "It didn't work." })
            val lines = text.lines()
            (if (lines.size > 60) lines.take(60).joinToString("\n") + "\n[${lines.size - 60} more. Search with a longer text to narrow it down.]" else text).ifEmpty { "Nothing found." }
        }

        override suspend fun checkPage(url: String) = probePage(context, url)

        override suspend fun openPreview(url: String): String {
            withContext(Dispatchers.Main) { showPage(url) }
            return "The page is open in the browser tab."
        }

        override suspend fun terminal(): String = terminalText()?.trim()?.takeLast(8_000)?.ifEmpty { null } ?: "The terminal is empty."
    }
}

/** Keeps the AI keys encrypted with a key that only this device's keystore has. */
class EncryptedVault(private val context: Context) : ProviderVault {
    private val prefs by lazy {
        EncryptedSharedPreferences.create(
            context, "ai_services", MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun read(): String? = prefs.getString("services", null)
    override fun write(text: String) { check(prefs.edit().putString("services", text).commit()) { "The key couldn't be saved" } }
}

/** Chats from the time when the AI screen used the Gemini website become ordinary sessions, once. */
fun importOldChats(filesDir: File, store: SessionStore) {
    val old = File(filesDir, "ai_history_v2.json")
    if (!old.isFile) return
    try {
        val list = JSONArray(old.readText())
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            val messages = o.getJSONArray("messages")
            if (messages.length() == 0) continue
            val said = (0 until messages.length()).map { messages.getJSONObject(it) }.map { (it.getString("role") == "user") to it.getString("content") }
            store.save(SavedSession(
                SessionInfo("old-" + o.getString("id").filter { it.isLetterOrDigit() || it == '-' }, o.optString("title").removeSuffix("..."), "", o.optLong("timestamp")),
                items = said.mapIndexed { n, (user, text) -> if (user) AgentItem.User(n.toLong(), text) else AgentItem.Answer(n.toLong(), text) },
                history = said.map { (user, text) -> ChatMessage(if (user) "user" else "assistant", text) },
            ))
        }
        old.renameTo(File(filesDir, "ai_history_v2.imported.json"))
    } catch (e: Exception) {
        Log.w("kodrix-agent", "The old AI chats couldn't be taken over", e)
    }
}
