package com.kodrix.zohaib.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.kodrix.zohaib.bridge.BinaryManager
import com.kodrix.zohaib.bridge.PtyBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException

/**
 * Experimental: Claude Code itself, installed from npm by the user and signed in through its own page in
 * the browser. Kodrix changes nothing in it, bundles nothing of it, and never reads or keeps the sign-in.
 * What Android lacks is supplied around it: the C library's loader (musl, MIT, in the app's assets), a
 * bash from Kodrix's packages, and a proxy on this device that looks up names.
 */
class AndroidClaudeCode(context: Context, private val binaries: BinaryManager, private val scope: CoroutineScope) {
    data class State(
        val version: String? = null,
        /** What is being done now, with how far it is; null when nothing is. */
        val busy: String? = null,
        val progress: Float = 0f,
        val signedIn: Boolean = false,
        val signingIn: Boolean = false,
        /** Its page is open in the browser and waits for the user. */
        val pageOpen: Boolean = false,
        val error: String? = null,
        val update: String? = null,
    )

    private val app = context.applicationContext
    private val files = app.filesDir
    private val dir = File(files, "claude-code")
    private val cpu = when (Build.SUPPORTED_ABIS.firstOrNull()) { "arm64-v8a" -> "arm64"; "x86_64" -> "x64"; else -> null }
    private val install = ClaudeCodeInstall(dir, cpu ?: "none")
    private val launcher = File(dir, "claude.sh")
    private var proxy: LoopbackProxy? = null
    private var signIn: Job? = null

    /** Claude Code has no build for 32-bit phones. */
    val isSupported get() = cpu != null

    private val _state = MutableStateFlow(State(version = install.installedVersion))
    val state = _state.asStateFlow()

    val agent = ClaudeCode { args, folder ->
        prepare()
        ProcessBuilder(
            listOf("/system/bin/sh", "-c", ". '$files/init.sh' >/dev/null 2>&1\ncd \"\$1\" || exit 1\nshift\necho ${ProcessTree.PID_MARK}\$\$\nexec /system/bin/sh '$launcher' \"\$@\"", "claude", folder.path) + args,
        ).directory(files).apply { environment().putAll(baseEnv()) }
    }

    private fun baseEnv(): Map<String, String> {
        val libs = app.applicationInfo.nativeLibraryDir
        return mapOf("PATH" to "$files/bin:$files/usr/git-exec:/system/bin:/system/xbin", "HOME" to files.path, "TMPDIR" to app.cacheDir.path, "APP_FILES_DIR" to files.path, "APP_LIB_DIR" to libs, "GIT_EXEC_PATH" to libs)
    }

    /** Everything around the program. Written on each start of the app, so an update of Kodrix reaches it. */
    @Synchronized
    private fun prepare() {
        if (proxy != null && launcher.isFile && install.loader.isFile) return
        dir.mkdirs()
        val tmp = File(dir, "tmp").apply { mkdirs() }
        if (!File(files, "init.sh").exists()) PtyBridge().setupEnvironment(app)
        app.assets.open("musl/ld-musl-$cpu").use { from -> File(dir, "ld.new").apply { outputStream().use { from.copyTo(it) }; setExecutable(true, true) }.renameTo(install.loader) }
        val p = proxy ?: LoopbackProxy().also { proxy = it }
        File(dir, "proxy").apply { delete(); createNewFile(); setReadable(false, false); setReadable(true, true); writeText(p.url) }
        // The program runs with the plain environment it expects; the commands it starts get Kodrix's back.
        File(dir, "commands-env.sh").writeText(
            """
            export LD_LIBRARY_PATH="${'$'}KODRIX_LD" NODE_OPTIONS="${'$'}KODRIX_NODE_OPTIONS" SSL_CERT_FILE="${'$'}KODRIX_CERTS" SHELL="$files/usr/bin/bash"
            [ -n "${'$'}KODRIX_PRELOAD" ] && export LD_PRELOAD="${'$'}KODRIX_PRELOAD"
            unset -f grep find rg 2>/dev/null; unalias grep find rg 2>/dev/null
            true
            """.trimIndent() + "\n",
        )
        launcher.writeText(
            """
            #!/system/bin/sh
            # Starts the Claude Code that the user installed, exactly as Anthropic published it.
            v=${'$'}(cat '$dir/current' 2>/dev/null) || { echo "Claude Code isn't installed. Add it in Kodrix: AI, Models."; exit 1; }
            export KODRIX_LD="${'$'}LD_LIBRARY_PATH" KODRIX_PRELOAD="${'$'}LD_PRELOAD" KODRIX_NODE_OPTIONS="${'$'}NODE_OPTIONS" KODRIX_CERTS="${'$'}SSL_CERT_FILE"
            unset LD_PRELOAD LD_LIBRARY_PATH NODE_OPTIONS SSL_CERT_FILE SSL_CERT_DIR
            export HTTPS_PROXY="${'$'}(cat '$dir/proxy')" NO_PROXY=localhost,127.0.0.1
            export SHELL='$files/usr/bin/bash' CLAUDE_CODE_TMPDIR='$tmp' CLAUDE_ENV_FILE='$dir/commands-env.sh' BROWSER='$dir/open-page.sh'
            export DISABLE_AUTOUPDATER=1
            exec '${install.loader}' '$dir/versions/'"${'$'}v"/claude "${'$'}@"
            """.trimIndent() + "\n",
        )
        // Its sign-in page opens in the user's browser: the program leaves the address here, Kodrix opens it.
        File(dir, "open-page.sh").apply { writeText("#!/system/bin/sh\nprintf '%s\\n' \"\$1\" > '$dir/page.new' && mv '$dir/page.new' '$dir/page'\n"); setExecutable(true, true) }
        launcher.setExecutable(true, true)
    }

    /** Makes `claude` work in the terminal too, for those who want its own screen. */
    private fun addToTerminal() {
        val bin = File(files, "usr/bin")
        if (bin.isDirectory) File(bin, "claude").apply { delete(); writeText("#!/system/bin/sh\nexec /system/bin/sh '$launcher' \"\$@\"\n"); setExecutable(true, true) }
    }

    /** Call when the app starts and Claude Code is in use. */
    fun wake() {
        if (install.installedVersion == null) return
        scope.launch(Dispatchers.IO) {
            try { prepare(); addToTerminal(); checkSignIn() } catch (e: IOException) { fail(e) }
            try { install.latest().version.let { v -> if (v != install.installedVersion) _state.update { it.copy(update = v) } } } catch (_: IOException) { /* offline */ }
        }
    }

    /** Installs the newest version, or updates to it. */
    fun install() {
        if (_state.value.busy != null) return
        scope.launch(Dispatchers.IO) {
            try {
                _state.update { it.copy(busy = "Looking for the newest version", progress = 0f, error = null) }
                val release = install.latest()
                if (!File(files, "usr/bin/bash").exists()) {
                    _state.update { it.copy(busy = "Installing bash, which Claude Code needs") }
                    binaries.prepare()
                    binaries.syncVersions()
                    val bash = binaries.searchPackages("bash").firstOrNull { it.name == "bash" } ?: throw IOException("Kodrix's package list can't be reached, so bash couldn't be installed")
                    binaries.installPackage(bash)
                    if (!File(files, "usr/bin/bash").exists()) throw IOException("bash couldn't be installed. Try it in Marketplace, Runtimes.")
                }
                _state.update { it.copy(busy = "Downloading Claude Code ${release.version}") }
                var shown = 0f
                install.install(release) { p -> if (p - shown > 0.01f || p == 1f) { shown = p; _state.update { it.copy(progress = p) } } }
                prepare()
                addToTerminal()
                _state.update { it.copy(busy = "Checking that it starts") }
                val said = run("--version")
                if (release.version !in said) throw IOException("It is installed but doesn't start here: ${said.trim().takeLast(300).ifEmpty { "it said nothing" }}")
                _state.update { it.copy(version = release.version, update = null, busy = null) }
                checkSignIn()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun remove() {
        cancelSignIn()
        scope.launch(Dispatchers.IO) {
            install.remove()
            File(files, "usr/bin/claude").delete()
            _state.value = State()
        }
    }

    /** Starts Claude Code's own sign-in and opens its page. The answer goes from the browser straight to the program. */
    fun signIn() {
        if (_state.value.signingIn || _state.value.version == null) return
        signIn = scope.launch(Dispatchers.IO) {
            _state.update { it.copy(signingIn = true, pageOpen = false, error = null) }
            val page = File(dir, "page").apply { delete() }
            var process: Process? = null
            try {
                process = agent.start(listOf("auth", "login", "--claudeai"), files)
                val p = process
                kotlin.concurrent.thread(isDaemon = true) { try { p.inputStream.bufferedReader().forEachLine { } } catch (_: IOException) { } }
                var opened = false
                val started = System.currentTimeMillis()
                val until = System.currentTimeMillis() + 10 * 60_000
                while (ProcessTree.isAlive(process) && System.currentTimeMillis() < until) {
                    if (!opened && page.isFile) {
                        val url = page.readText().trim()
                        val uri = Uri.parse(url)
                        if (uri.scheme != "https" || SIGN_IN_SITES.none { uri.host == it }) throw IOException("Claude Code wanted to open an unexpected page, so Kodrix didn't")
                        app.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        opened = true
                        page.delete()
                        _state.update { it.copy(pageOpen = true) }
                    }
                    if (!opened && System.currentTimeMillis() - started > 30_000) break
                    delay(200)
                }
                checkSignIn()
                if (!_state.value.signedIn) _state.update { it.copy(error = if (opened) "The sign-in wasn't finished." else "The sign-in page didn't open. You can also sign in from the terminal: type claude auth login") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            } finally {
                process?.let { if (ProcessTree.isAlive(it)) it.destroy() }
                page.delete()
                _state.update { it.copy(signingIn = false, pageOpen = false) }
            }
        }
    }

    fun cancelSignIn() { signIn?.cancel() }

    fun signOut() { scope.launch(Dispatchers.IO) { try { run("auth", "logout"); checkSignIn() } catch (e: IOException) { fail(e) } } }

    /** Asks the program itself whether it is signed in; Kodrix doesn't look into its files. */
    private fun checkSignIn() {
        val said = run("auth", "status", "--json")
        val answer = try { agentJson.parseToJsonElement(said.substring(said.indexOf('{').coerceAtLeast(0))) as? JsonObject } catch (_: Exception) { null }
        _state.update { it.copy(signedIn = answer?.get("loggedIn").textOrNull() == "true") }
    }

    private fun run(vararg args: String): String {
        val p = agent.start(args.toList(), files)
        p.outputStream.close()
        val text = StringBuilder()
        val reader = kotlin.concurrent.thread(isDaemon = true) { try { p.inputStream.bufferedReader().forEachLine { if (!it.startsWith(ProcessTree.PID_MARK)) text.append(it).append('\n') } } catch (_: IOException) { } }
        reader.join(60_000)
        if (ProcessTree.isAlive(p)) p.destroy()
        return text.toString()
    }

    private fun fail(e: Exception) = _state.update { it.copy(busy = null, version = install.installedVersion, error = e.message ?: e.javaClass.simpleName) }

    private companion object {
        val SIGN_IN_SITES = setOf("claude.ai", "claude.com", "www.claude.com", "platform.claude.com", "console.anthropic.com")
    }
}
