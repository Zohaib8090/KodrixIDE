package com.kodrix.zohaib.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

data class CommandResult(val output: String, val exitCode: Int?, val timedOut: Boolean = false) {
    fun forModel(): String {
        val body = output.trim().ifEmpty { "(no output)" }
        return when {
            timedOut -> "$body\n[stopped: it ran past the time limit. For a server or watcher, use background=true]"
            else -> "$body\n[exit code ${exitCode ?: "unknown"}]"
        }
    }
}

/** Keeps the start and the end of a long output. Errors are usually at the end, so the end gets more room. */
class OutputBuffer(private val headLimit: Int = 6_000, private val tailLimit: Int = 18_000) {
    private val head = StringBuilder()
    private val tail = StringBuilder()
    private var dropped = 0L

    @Synchronized
    fun append(text: String) {
        var rest = text
        if (head.length < headLimit) {
            val n = minOf(headLimit - head.length, rest.length)
            head.append(rest, 0, n)
            rest = rest.substring(n)
        }
        if (rest.isEmpty()) return
        tail.append(rest)
        if (tail.length > tailLimit * 2) trim()
    }

    private fun trim() {
        val cut = tail.length - tailLimit
        if (cut > 0) { tail.delete(0, cut); dropped += cut }
    }

    @Synchronized
    fun text(): String {
        trim()
        val gap = if (dropped > 0) "\n[... $dropped characters left out ...]\n" else ""
        return clean(head.toString() + gap + tail)
    }

    @Synchronized
    fun clear() { head.clear(); tail.clear(); dropped = 0 }

    companion object {
        private val ansi = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]|\u001B\\][^\u0007]*\u0007")

        /** Drops colour codes, and the overwritten states of progress bars. */
        fun clean(s: String): String = ansi.replace(s, "").replace("\r\n", "\n").lineSequence()
            .joinToString("\n") { it.trimEnd('\r').substringAfterLast('\r') }
    }
}

/**
 * Runs shell commands in the project. [builder] makes a process for a script, so the app can put the
 * command in the same environment as its terminal.
 */
class CommandRunner(private val builder: (script: String) -> ProcessBuilder) {
    private class Background(val process: Process, val pid: () -> Int?, val output: OutputBuffer, val command: String)

    private val background = ConcurrentHashMap<Int, Background>()
    private val nextId = AtomicInteger(1)

    suspend fun run(command: String, timeoutMs: Long, onOutput: (String) -> Unit = {}): CommandResult = withContext(Dispatchers.IO) {
        val out = OutputBuffer()
        val (process, pump, pid) = launch(command) { out.append(it); onOutput(it) }
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        try {
            while (isActive && alive(process) && System.nanoTime() < deadline) delay(25)
            if (alive(process)) {
                ProcessTree.kill(process, pid())
                pump.join(1_000)
                return@withContext CommandResult(out.text(), null, timedOut = true)
            }
            // A child left in the background keeps the pipe open; don't wait for it.
            pump.join(1_500)
            CommandResult(out.text(), process.exitValue())
        } finally {
            if (alive(process)) ProcessTree.kill(process, pid())
        }
    }

    /** Starts something that keeps running and returns its number and what it printed in the first moments. */
    suspend fun start(command: String, settleMs: Long = 3_000): String = withContext(Dispatchers.IO) {
        val out = OutputBuffer()
        val (process, _, pid) = launch(command) { out.append(it) }
        val id = nextId.getAndIncrement()
        background[id] = Background(process, pid, out, command)
        val until = System.nanoTime() + settleMs * 1_000_000
        while (alive(process) && System.nanoTime() < until) delay(50)
        read(id)
    }

    fun read(id: Int): String {
        val b = background[id] ?: throw IllegalArgumentException("There is no background process $id")
        val text = b.output.text().trim().ifEmpty { "(nothing printed since the last look)" }
        b.output.clear()
        val state = if (alive(b.process)) "running" else "ended, exit code ${b.process.exitValue()}"
        return "$text\n[background process $id: $state]"
    }

    fun stop(id: Int): String {
        val b = background.remove(id) ?: throw IllegalArgumentException("There is no background process $id")
        if (alive(b.process)) ProcessTree.kill(b.process, b.pid())
        return "Stopped background process $id (${b.command.take(80)})"
    }

    fun stopAll() { background.keys.toList().forEach { id -> runCatching { stop(id) } } }

    fun running(): Map<Int, String> = background.filterValues { alive(it.process) }.mapValues { it.value.command }

    private fun launch(command: String, sink: (String) -> Unit): Triple<Process, Thread, () -> Int?> {
        // The first line gives the shell's pid: Process has no pid() on Android.
        val pb = builder("echo $PID_MARK\$\$\n$command").redirectErrorStream(true)
        pb.redirectInput(File("/dev/null")) // nothing can wait for a typed answer
        pb.environment().putAll(QUIET_ENV)
        val process = pb.start()
        var pid: Int? = null
        val pump = thread(name = "agent-output", isDaemon = true) {
            val reader = process.inputStream.bufferedReader(Charsets.UTF_8)
            val buf = CharArray(4096)
            var first: StringBuilder? = StringBuilder()
            try {
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    val pending = first
                    if (pending == null) { sink(String(buf, 0, n)); continue }
                    pending.append(buf, 0, n)
                    val end = pending.indexOf("\n")
                    if (end >= 0) {
                        val line = pending.substring(0, end)
                        if (line.startsWith(PID_MARK)) {
                            pid = line.removePrefix(PID_MARK).trim().toIntOrNull()
                            sink(pending.substring(end + 1))
                        } else sink(pending.toString())
                        first = null
                    }
                }
            } catch (_: java.io.IOException) { /* killed */ }
            first?.let { if (it.isNotEmpty() && !it.startsWith(PID_MARK)) sink(it.toString()) }
        }
        return Triple(process, pump) { pid }
    }

    private fun alive(p: Process) = ProcessTree.isAlive(p)

    private companion object {
        const val PID_MARK = ProcessTree.PID_MARK
        val QUIET_ENV = mapOf(
            "CI" to "1", "TERM" to "dumb", "NO_COLOR" to "1", "PAGER" to "cat", "GIT_PAGER" to "cat",
            "GIT_TERMINAL_PROMPT" to "0", "GIT_EDITOR" to "true", "npm_config_fund" to "false", "npm_config_audit" to "false",
        )
    }
}

/** Ends a program together with everything it started; ending only the first would leave a dev server behind. */
internal object ProcessTree {
    /** A shell prints this and its pid as its first line: Process has no pid() on Android. */
    const val PID_MARK = "__kodrix_pid="

    fun isAlive(p: Process): Boolean = try { p.exitValue(); false } catch (_: IllegalThreadStateException) { true }

    fun kill(process: Process, pid: Int?) {
        if (pid != null) {
            val parents = HashMap<Int, MutableList<Int>>()
            File("/proc").listFiles()?.forEach { d ->
                val p = d.name.toIntOrNull() ?: return@forEach
                val stat = try { File(d, "stat").readText() } catch (_: Exception) { return@forEach }
                val ppid = stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull() ?: return@forEach
                parents.getOrPut(ppid) { mutableListOf() }.add(p)
            }
            val all = mutableListOf(pid)
            var i = 0
            while (i < all.size) all.addAll(parents[all[i++]].orEmpty())
            try {
                ProcessBuilder(listOf("kill", "-9") + all.map { it.toString() }).redirectErrorStream(true).start().waitFor()
            } catch (_: Exception) { }
        }
        process.destroy()
    }
}
