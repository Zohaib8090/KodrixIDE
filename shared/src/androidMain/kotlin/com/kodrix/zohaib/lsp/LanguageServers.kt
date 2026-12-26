package com.kodrix.zohaib.lsp

import android.app.Application
import android.util.Log
import com.kodrix.zohaib.bridge.BinaryManager
import com.kodrix.zohaib.runtime.RuntimeExec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Starts a language server for the files that are open in the editor and keeps it up to date.
 *
 * Where a server comes from, in this order:
 *  1. an installed runtime whose manifest declares one (Marketplace → Runtimes),
 *  2. the npm-based servers for web languages and shell scripts, installed on first use,
 *  3. clangd or pylsp left by an older version of the app.
 */
class LanguageServers(
    private val app: Application,
    private val scope: CoroutineScope,
    private val binaries: BinaryManager,
    private val projectDir: () -> File?,
    private val showMessage: (String) -> Unit,
) {
    /** What the editor shows about the server behind a file. */
    data class Status(val name: String, val state: State, val detail: String = "")
    enum class State { INSTALLING, STARTING, READY, FAILED }

    private class Launch(val key: String, val name: String, val command: List<String>, val env: Map<String, String>)

    private val filesDir: File = app.filesDir
    private val serversDir = File(filesDir, "lsp")
    private val sessions = ConcurrentHashMap<String, LspSession>()
    private val startLock = Mutex()
    private val installLock = Mutex()
    private val failures = ConcurrentHashMap<String, Int>()
    /** When a server last reported on a path. */
    private val reportedAt = ConcurrentHashMap<String, Long>()
    private val suggested = ConcurrentHashMap.newKeySet<String>()

    private val _diagnostics = MutableStateFlow<Map<String, List<Diagnostic>>>(emptyMap())
    /** Problems reported by the servers, by absolute file path. */
    val diagnostics = _diagnostics.asStateFlow()

    private val _status = MutableStateFlow<Map<String, Status>>(emptyMap())
    /** Server state by file extension. */
    val status = _status.asStateFlow()

    /** The APK's own Node: always there and always allowed to run, unlike a downloaded one. */
    private val node: File get() = File(app.applicationInfo.nativeLibraryDir, "libnode_bin.so")

    private fun languageId(extension: String): String? = when (extension.lowercase()) {
        "html", "htm" -> "html"
        "css", "scss", "less" -> extension.lowercase()
        "json", "jsonc" -> extension.lowercase()
        "js", "mjs", "cjs" -> "javascript"
        "jsx" -> "javascriptreact"
        "ts", "mts", "cts" -> "typescript"
        "tsx" -> "typescriptreact"
        "sh", "bash" -> "shellscript"
        "c" -> "c"
        "cpp", "cc", "cxx", "h", "hpp" -> "cpp"
        "py" -> "python"
        else -> null
    }

    // ── What the editor calls ────────────────────────────────────────────────

    /** Call when a file is shown. Starts its server when needed and opens the file there. */
    fun open(file: File, text: String) {
        scope.launch(Dispatchers.IO) { openNow(file, text) }
    }

    private suspend fun openNow(file: File, text: String): LspSession? {
        val ext = file.extension.lowercase()
        if (ext.isEmpty()) return null
        return try {
            // One at a time: two files opened together must not start the same server twice.
            startLock.withLock {
                val launch = findServer(ext, file) ?: return null
                val session = sessions[launch.key] ?: start(launch, ext) ?: return null
                setStatus(ext, Status(launch.name, State.READY))
                val id = binaries.languageRuntimeFor(ext)?.languageId ?: languageId(ext) ?: ext
                session.open(file.absolutePath, id, text)
                session
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Language support for ${file.name} failed", e)
            setStatus(ext, Status(ext, State.FAILED, e.message.orEmpty()))
            null
        }
    }

    fun change(file: File, text: String) = sessionOf(file)?.change(file.absolutePath, text)

    fun saved(file: File) = sessionOf(file)?.saved(file.absolutePath)

    fun close(file: File) {
        sessionOf(file)?.close(file.absolutePath)
        _diagnostics.update { it - file.absolutePath }
    }

    fun isTrigger(file: File, typed: Char): Boolean = sessionOf(file)?.triggerCharacters?.contains(typed) == true

    suspend fun complete(file: File, text: String, offset: Int): List<CompletionItem> =
        sessionOf(file)?.complete(file.absolutePath, text, offset).orEmpty()

    /**
     * What the server says about [file] as it is on disk now, or null when none is running for
     * this kind of file or it does not answer in time.
     */
    suspend fun check(file: File): List<Diagnostic>? {
        if (_status.value[file.extension.lowercase()]?.state != State.READY) return null
        val path = file.absolutePath
        val wasOpen = sessionOf(file) != null
        val asked = System.nanoTime()
        openNow(file, file.readText()) ?: return null
        // Servers send a first, often incomplete, list quickly; give them a moment to finish it.
        val answered = withTimeoutOrNull(4_000) { while ((reportedAt[path] ?: 0L) < asked) delay(100); delay(400); true }
        val found = if (answered == null) null else _diagnostics.value[path].orEmpty()
        if (!wasOpen) close(file)
        return found
    }

    /** Backs `kodrix complete`: the same server and request as the editor uses. */
    suspend fun probe(file: File, offset: Int?): List<String> {
        val text = file.readText()
        val at = offset?.coerceIn(0, text.length) ?: text.length
        val wasOpen = sessionOf(file) != null
        val session = withContext(Dispatchers.IO) { openNow(file, text) } ?: return emptyList()
        try {
            // A server can answer with nothing while it is still reading the project.
            repeat(30) {
                val labels = session.complete(file.absolutePath, text, at).map { it.label }
                // Like the editor's list: what continues the typed word comes first.
                val typed = text.substring(0, at).takeLastWhile { it.isLetterOrDigit() || it == '_' }
                if (labels.isNotEmpty()) return labels.sortedByDescending { it.startsWith(typed, ignoreCase = true) }
                delay(3000)
            }
            return emptyList()
        } finally {
            if (!wasOpen) close(file)
        }
    }

    /** Stops the server of a paused runtime right away, so it frees its memory. */
    fun runtimePaused(tool: String, extensions: Set<String>) {
        sessions.remove("runtime:$tool")?.let { session ->
            _diagnostics.update { it - session.openPaths }
            session.stop()
        }
        _status.update { it - extensions }
    }

    fun runtimeResumed(extensions: Set<String>) = extensions.forEach { suggested.remove("paused:$it") }

    fun stopAll() {
        sessions.values.forEach { it.stop() }
        sessions.clear()
        _diagnostics.value = emptyMap()
        _status.value = emptyMap()
    }

    private fun sessionOf(file: File): LspSession? =
        sessions.values.firstOrNull { file.absolutePath in it.openPaths }

    private fun setStatus(ext: String, status: Status) = _status.update { it + (ext to status) }

    private fun suggestOnce(key: String, message: String) {
        if (suggested.add(key)) showMessage(message)
    }

    // ── Finding a server ─────────────────────────────────────────────────────

    private suspend fun findServer(ext: String, file: File): Launch? {
        binaries.pausedToolFor(ext)?.let { tool ->
            suggestOnce("paused:$ext", "$tool is paused. Resume it in Marketplace > Runtimes for autocomplete.")
            return null
        }
        binaries.languageRuntimeFor(ext)?.let { runtime ->
            if (runtime.manifest.lsp != null) return runtimeServer(runtime)
        }
        when (val id = languageId(ext)) {
            "c", "cpp" -> olderClangd()?.let { return it }
            "python" -> olderPylsp()?.let { return it }
            null -> Unit
            else -> return webServer(ext, id, file)
        }
        // Nothing here yet, but the Marketplace may have it.
        binaries.installableLanguageFor(ext)?.let { name ->
            suggestOnce(ext, "Install $name from Marketplace > Runtimes to run .$ext files and get autocomplete.")
        }
        return null
    }

    /** `${node}` in a manifest means the built-in Node, for servers written in JavaScript. */
    private fun runtimeServer(runtime: BinaryManager.LanguageRuntime): Launch {
        val manifest = runtime.manifest
        val argv = manifest.lsp!!.command.map {
            it.replace("\${node}", node.absolutePath).replace("\${install}", runtime.installDir.absolutePath)
        }
        val program = File(argv.first())
        val key = "runtime:${manifest.tool}"
        val name = manifest.displayName.ifEmpty { manifest.tool }
        if (program.absolutePath == node.absolutePath) {
            // usr/bin holds wrappers, so a server that starts the language's own tool finds one that runs.
            val env = nodeEnvironment() + ("NODE_OPTIONS" to "") +
                manifest.env.mapValues { RuntimeExec.expand(it.value, runtime.installDir) }
            return Launch(key, name, argv, env)
        }
        return Launch(
            key, name,
            RuntimeExec.command(app, program, argv.drop(1)),
            RuntimeExec.environment(app, runtime.installDir, program, manifest.env)
        )
    }

    private class WebServer(val key: String, val name: String, val packages: List<String>, val program: String, val argument: String)

    private fun webServerFor(languageId: String): WebServer = when (languageId) {
        "html" -> WebServer("html", "HTML", WEB_PACKAGES, "vscode-html-language-server", "--stdio")
        "css", "scss", "less" -> WebServer("css", "CSS", WEB_PACKAGES, "vscode-css-language-server", "--stdio")
        "json", "jsonc" -> WebServer("json", "JSON", WEB_PACKAGES, "vscode-json-language-server", "--stdio")
        "shellscript" -> WebServer("shell", "Shell", listOf("bash-language-server"), "bash-language-server", "start")
        // typescript 7 has no lib/tsserver.js, which this server needs.
        else -> WebServer("typescript", "TypeScript", listOf("typescript@5", "typescript-language-server"), "typescript-language-server", "--stdio")
    }

    private suspend fun webServer(ext: String, languageId: String, file: File): Launch? {
        val server = webServerFor(languageId)
        val name = if (languageId.startsWith("javascript")) "JavaScript" else server.name
        val program = File(serversDir, "node_modules/.bin/${server.program}")
        fun complete() = program.exists() &&
            (server.key != "typescript" || File(serversDir, "node_modules/typescript/lib/tsserver.js").exists())

        if (!complete()) {
            // One try per app start: a package npm calls installed but that lacks files would loop forever.
            if (!suggested.add("install:${server.key}")) return null
            setStatus(ext, Status(name, State.INSTALLING))
            val problem = install(server)
            if (problem != null || !complete()) {
                Log.e(TAG, "Setting up $name failed: $problem")
                setStatus(ext, Status(name, State.FAILED, problem ?: "the download is incomplete"))
                showMessage("$name autocomplete could not be set up: ${problem ?: "the download is incomplete"}. It tries again when the app restarts.")
                return null
            }
        }
        return Launch(
            "web:${server.key}", name,
            listOf(node.absolutePath, program.absolutePath, server.argument),
            nodeEnvironment()
        )
    }

    private fun olderClangd(): Launch? {
        val root = File(filesDir, "versions/clang").listFiles().orEmpty()
            .filter { File(it, "usr/bin/clangd").exists() || File(it, "bin/clangd").exists() }
            .maxByOrNull { it.name } ?: return null
        val prefix = if (File(root, "usr/bin/clangd").exists()) File(root, "usr") else root
        val lib = File(root, "usr/lib").takeIf { it.isDirectory } ?: File(root, "lib")
        val env = baseEnvironment() + mapOf(
            "PATH" to "${prefix.path}/bin:/system/bin:/system/xbin",
            "LD_LIBRARY_PATH" to "${lib.path}:${filesDir.path}/lib",
            "CPATH" to "${root.path}/sysroot/usr/include",
        )
        return Launch("older:clangd", "C/C++", listOf("${prefix.path}/bin/clangd"), env)
    }

    private fun olderPylsp(): Launch? {
        val root = File(filesDir, "versions/python").listFiles().orEmpty()
            .filter { File(it, "bin/python3").exists() && File(it, "bin/pylsp").exists() }
            .maxByOrNull { it.name } ?: return null
        val env = baseEnvironment() + mapOf(
            "PATH" to "${root.path}/bin:/system/bin:/system/xbin",
            "LD_LIBRARY_PATH" to "${root.path}/lib",
            "PYTHONHOME" to root.path,
        )
        return Launch("older:pylsp", "Python", listOf("${root.path}/bin/python3", "${root.path}/bin/pylsp"), env)
    }

    // ── Running a server ─────────────────────────────────────────────────────

    private suspend fun start(launch: Launch, ext: String): LspSession? {
        if ((failures[launch.key] ?: 0) >= MAX_FAILURES) return null
        val project = projectDir()?.takeIf { it.isDirectory } ?: return null
        setStatus(ext, Status(launch.name, State.STARTING))
        if (ext == "md" || ext == "markdown") markProjectForMarksman(project)

        val client = LspClient(launch.command, project.absolutePath, launch.env)
        if (ext == "toml") client.settings = TOML_SETTINGS
        val session = LspSession(client, scope)
        client.onDiagnosticsReceived = { params ->
            pathOfUri(params.uri)?.let { path ->
                reportedAt[path] = System.nanoTime()
                _diagnostics.update { if (params.diagnostics.isEmpty()) it - path else it + (path to params.diagnostics) }
            }
        }
        client.onExit = { serverEnded(launch, ext, session) }

        val problem = if (client.start()) session.start(project.absolutePath, android.os.Process.myPid(), if (ext in JSON_FILES) JSON_SCHEMAS else emptyList(), client.settings.isNotEmpty(),
            // Asked before it has read PHP's own functions, Intelephense answers with nothing and keeps to that answer.
            readyWith = if (ext == "php") "indexingEnded" else null) else "it could not be started"
        if (problem != null) {
            session.stop()
            failures.merge(launch.key, 1, Int::plus)
            setStatus(ext, Status(launch.name, State.FAILED, problem))
            Log.e(TAG, "${launch.name} language server: $problem")
            return null
        }
        sessions[launch.key] = session
        return session
    }

    private fun serverEnded(launch: Launch, ext: String, session: LspSession) {
        if (!sessions.remove(launch.key, session)) return
        Log.w(TAG, "${launch.name} language server ended by itself")
        failures.merge(launch.key, 1, Int::plus)
        _diagnostics.update { it - session.openPaths }
        session.stop()
        setStatus(ext, Status(launch.name, State.FAILED, "it stopped. Reopen the file to start it again"))
    }

    /** Marksman ignores the other files of a folder that has neither .git nor this file. */
    private fun markProjectForMarksman(project: File) {
        try {
            if (!File(project, ".git").exists()) File(project, ".marksman.toml").createNewFile()
        } catch (e: Exception) {
            Log.w(TAG, "Could not add .marksman.toml: ${e.message}")
        }
    }

    private fun baseEnvironment(): Map<String, String> = mapOf(
        "HOME" to filesDir.path,
        "USER" to "kodrix",
        "TMPDIR" to File(filesDir, "tmp").apply { mkdirs() }.path,
    )

    private fun nodeEnvironment(): Map<String, String> = baseEnvironment() + mapOf(
        // Node stops at once when a required file is missing.
        "NODE_OPTIONS" to File(filesDir, "usr/etc/dns-override.js").let { if (it.exists()) "--require ${it.path}" else "" },
        "LD_LIBRARY_PATH" to "${filesDir.path}/lib",
        "PATH" to "${filesDir.path}/usr/bin:${filesDir.path}/bin:${app.applicationInfo.nativeLibraryDir}:/system/bin:/system/xbin",
        "NODE_PATH" to "${serversDir.path}/node_modules:${filesDir.path}/npm_pkg/node_modules",
        "OPENSSL_CONF" to "/dev/null",
        "APP_FILES_DIR" to filesDir.path,
    )

    // ── Installing the npm-based servers ─────────────────────────────────────

    /** Returns null when it worked, otherwise what went wrong. */
    private suspend fun install(server: WebServer): String? = installLock.withLock {
        val npm = File(filesDir, "npm_pkg/bin/npm-cli.js")
        // Right after the first start npm may still be unpacking.
        var waited = 0
        while (!npm.exists() && waited++ < 60) delay(1000)
        if (!node.exists() || !npm.exists()) return "Node.js is missing from this install"

        serversDir.mkdirs()
        // Node refuses to run in a folder whose package.json is broken, and older versions left one.
        val packageJson = File(serversDir, "package.json")
        if (runCatching { org.json.JSONObject(packageJson.readText()) }.isFailure) {
            packageJson.writeText("{\n  \"name\": \"kodrix-lsp\",\n  \"version\": \"1.0.0\",\n  \"private\": true\n}\n")
        }
        if (server.key == "typescript") {
            // npm takes a folder with missing files for an installed package, so start clean.
            File(serversDir, "node_modules/typescript").deleteRecursively()
        }
        return try {
            val command = listOf(node.path, npm.path, "install") + server.packages +
                listOf("--no-fund", "--no-audit", "--prefix", serversDir.path)
            val process = ProcessBuilder(command).directory(serversDir).redirectErrorStream(true)
                .apply { environment().putAll(nodeEnvironment()) }.start()
            process.outputStream.close()
            var firstError: String? = null
            File(serversDir, "install.log").bufferedWriter().use { log ->
                process.inputStream.bufferedReader().forEachLine { line ->
                    log.appendLine(line)
                    val text = line.trim()
                    if (firstError == null && ERROR_LINE.containsMatchIn(text)) firstError = text.replace(ERROR_LINE, "").trim()
                }
            }
            if (process.waitFor() == 0) null else firstError ?: "npm failed"
        } catch (e: java.io.IOException) {
            e.message ?: "npm could not run"
        }
    }

    private companion object {
        const val TAG = "LanguageServers"
        const val MAX_FAILURES = 3
        /** Taplo can no longer read the online list of file descriptions, so the usual ones are named here. */
        val TOML_SETTINGS = mapOf(
            "evenBetterToml" to kotlinx.serialization.json.Json.parseToJsonElement(
                """{"schema":{"enabled":true,"catalogs":[],"associations":{
                    ".*Cargo\\.toml$":"https://www.schemastore.org/cargo.json",
                    ".*pyproject\\.toml$":"https://www.schemastore.org/pyproject.json",
                    ".*netlify\\.toml$":"https://www.schemastore.org/netlify.json"}}}"""
            )
        )
        val JSON_FILES = setOf("json", "jsonc")
        /** What may be in well-known files. The JSON server downloads these descriptions itself. */
        val JSON_SCHEMAS = listOf(
            "json/schemaAssociations" to kotlinx.serialization.json.Json.parseToJsonElement(
                """{"package.json":["https://www.schemastore.org/package.json"],
                    "tsconfig.json":["https://www.schemastore.org/tsconfig.json"],
                    "tsconfig.*.json":["https://www.schemastore.org/tsconfig.json"],
                    "jsconfig.json":["https://www.schemastore.org/jsconfig.json"],
                    "composer.json":["https://getcomposer.org/schema.json"]}"""
            )
        )
        val WEB_PACKAGES = listOf("vscode-langservers-extracted")
        val ERROR_LINE = Regex("^npm (error|ERR!)\\s*(?=\\S*\\s\\S)")
    }
}
