package com.kodrix.zohaib.git

import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class GitResult(val exitCode: Int, val output: String, val error: String) {
    val ok: Boolean get() = exitCode == 0

    /** The one line of git's answer worth showing. */
    val summary: String get() {
        val lines = (error.ifBlank { output }).lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("hint:") }
        val line = lines.firstOrNull { it.startsWith("fatal:") || it.startsWith("error:") || it.startsWith("! [") } ?: lines.firstOrNull()
        return line?.removePrefix("fatal: ")?.removePrefix("error: ") ?: "git ended with code $exitCode"
    }
}

/** Sign-in for one server, handed to git through its environment so it is never written to disk. */
data class GitLogin(val server: String, val user: String, val token: String)

/** Runs the git program in one folder. */
class GitClient(
    private val program: String,
    private val folder: File,
    private val environment: Map<String, String>,
    private val login: GitLogin? = null,
) {
    fun run(vararg args: String, onProgress: ((String) -> Unit)? = null): GitResult {
        val builder = ProcessBuilder(listOf(program) + args).directory(folder)
        builder.environment().apply {
            putAll(environment)
            // Without a terminal to type in, a password question would wait forever.
            put("GIT_TERMINAL_PROMPT", "0")
            put("GIT_EDITOR", "true")
            put("LC_ALL", "C")
            login?.let { putAll(loginEnvironment(it)) }
        }
        val process = try {
            builder.start()
        } catch (e: java.io.IOException) {
            return GitResult(-1, "", "git could not be started: ${e.message}")
        }
        process.outputStream.close()
        // Both pipes are read at once: git stops when either is full.
        val error = StringBuilder()
        val errorReader = thread(isDaemon = true) {
            try {
                process.errorStream.bufferedReader().use { reader ->
                    val line = StringBuilder()
                    while (true) {
                        val c = reader.read()
                        if (c == -1 || c == '\n'.code || c == '\r'.code) {
                            val text = line.toString()
                            line.setLength(0)
                            if (text.isNotBlank()) {
                                onProgress?.invoke(text.trim())
                                if (c != '\r'.code) synchronized(error) { error.appendLine(text) }
                            }
                            if (c == -1) break
                        } else {
                            line.append(c.toChar())
                        }
                    }
                }
            } catch (_: java.io.IOException) {
                // The process was stopped.
            }
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val code = process.waitFor()
        errorReader.join(TimeUnit.SECONDS.toMillis(5))
        return GitResult(code, output, synchronized(error) { error.toString() })
    }

    companion object {
        /** `https://host` of a repository address, or null for anything that isn't https. */
        fun serverOf(url: String): String? = try {
            val uri = java.net.URI(url.trim())
            if (uri.scheme == "https" && uri.host != null) "https://${uri.host}" + (if (uri.port > 0) ":${uri.port}" else "") else null
        } catch (_: Exception) {
            null
        }

        /** The folder name git itself would pick for [url]. */
        fun nameOf(url: String): String =
            url.trim().trimEnd('/').substringAfterLast('/').substringAfterLast(':').removeSuffix(".git")

        /** Sends the login as a header to its own server only. */
        fun loginEnvironment(login: GitLogin): Map<String, String> {
            val basic = Base64.getEncoder().encodeToString("${login.user}:${login.token}".toByteArray())
            return mapOf(
                "GIT_CONFIG_COUNT" to "1",
                "GIT_CONFIG_KEY_0" to "http.${login.server}/.extraHeader",
                "GIT_CONFIG_VALUE_0" to "Authorization: Basic $basic",
            )
        }
    }
}

data class ChangedFile(val path: String, val status: String, val staged: Boolean)
data class LoggedCommit(val hash: String, val message: String, val author: String, val date: String)

/** Reads git's machine formats. */
object GitOutput {
    /** From `git status --porcelain -z -uall`. A file changed after being staged is listed twice. */
    fun status(output: String): List<ChangedFile> {
        val entries = output.split('\u0000')
        val result = ArrayList<ChangedFile>()
        var i = 0
        while (i < entries.size) {
            val entry = entries[i++]
            if (entry.length < 4) continue
            val index = entry[0]
            val worktree = entry[1]
            val path = entry.substring(3)
            // A rename is followed by the old name.
            if (index == 'R' || index == 'C') i++
            val conflict = index == 'U' || worktree == 'U' || (index == 'A' && worktree == 'A') || (index == 'D' && worktree == 'D')
            when {
                index == '?' -> result += ChangedFile(path, "?", false)
                index == '!' -> Unit
                conflict -> result += ChangedFile(path, "!", false)
                else -> {
                    if (index != ' ') result += ChangedFile(path, index.toString(), true)
                    if (worktree != ' ') result += ChangedFile(path, worktree.toString(), false)
                }
            }
        }
        return result
    }

    const val LOG_FORMAT = "--pretty=format:%h%x1f%s%x1f%an%x1f%ar"

    fun log(output: String): List<LoggedCommit> = output.lines().mapNotNull { line ->
        val parts = line.split('\u001f')
        if (parts.size == 4) LoggedCommit(parts[0], parts[1], parts[2], parts[3]) else null
    }

    /** From `git branch -a --format=%(refname)`: local names, then remote ones without a local copy. */
    fun branches(output: String): List<String> {
        val refs = output.lines().map { it.trim() }
        val local = refs.filter { it.startsWith("refs/heads/") }.map { it.removePrefix("refs/heads/") }
        val remote = refs.filter { it.startsWith("refs/remotes/") && !it.endsWith("/HEAD") }
            .map { it.removePrefix("refs/remotes/").substringAfter('/') }
        return (local + remote).distinct()
    }

    private val PERCENT = Regex("(\\d+)%")

    /** Clone progress from 0 to 100 over its two long parts, or null for other lines. */
    fun clonePercent(line: String): Int? {
        val percent = PERCENT.find(line)?.groupValues?.get(1)?.toInt() ?: return null
        return when {
            line.contains("Receiving objects") -> percent * 80 / 100
            line.contains("Resolving deltas") -> 80 + percent * 15 / 100
            line.contains("Updating files") -> 95 + percent * 5 / 100
            else -> null
        }
    }
}
