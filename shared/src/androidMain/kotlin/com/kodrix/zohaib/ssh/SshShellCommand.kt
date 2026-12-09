package com.kodrix.zohaib.ssh

import android.content.Context
import com.kodrix.zohaib.bridge.PtyBridge
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.Signal
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.SignalListener
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream
import kotlin.concurrent.thread

/**
 * One SSH channel. An interactive login gets a real PTY running the same shell as the
 * in-app terminal; `ssh host <command>` runs the command with init.sh sourced first.
 */
internal class SshShellCommand(private val context: Context, private val command: String?) : Command {
    private lateinit var input: InputStream
    private lateinit var output: OutputStream
    private lateinit var error: OutputStream
    private var exit: ExitCallback? = null
    private var process: Process? = null
    private var pty: PtyBridge? = null

    override fun setInputStream(stream: InputStream) { input = stream }
    override fun setOutputStream(stream: OutputStream) { output = stream }
    override fun setErrorStream(stream: OutputStream) { error = stream }
    override fun setExitCallback(callback: ExitCallback) { exit = callback }

    override fun start(channel: ChannelSession, env: Environment) {
        val initScript = File(context.filesDir, "init.sh")
        if (!initScript.exists()) PtyBridge().setupEnvironment(context)
        if (command == null && env.env.containsKey(Environment.ENV_TERM)) startInteractive(env)
        else if (command == "kodrix" || command?.startsWith("kodrix ") == true) startCli(command)
        else startProcess(initScript)
    }

    private fun startCli(line: String) {
        thread(name = "ssh-kodrix", isDaemon = true) {
            val out = PrintStream(output, true)
            val cli = SshServerManager.cli
            val code = if (cli == null) {
                out.println("Kodrix is still starting; try again.")
                1
            } else {
                try {
                    cli.run(line.trim().split(Regex("\\s+")).drop(1), out)
                } catch (e: Throwable) {
                    out.println("Failed: ${e.message ?: e.javaClass.simpleName}")
                    1
                }
            }
            finish(code)
        }
    }

    private fun startInteractive(env: Environment) {
        fun size(name: String, fallback: Int) = env.env[name]?.toIntOrNull() ?: fallback
        val bridge = PtyBridge()
        bridge.startShell(
            context,
            rows = size(Environment.ENV_LINES, 24),
            cols = size(Environment.ENV_COLUMNS, 80),
            setup = false
        )
        if (bridge.getFd() == -1) {
            finish(1, "Could not open a terminal")
            return
        }
        pty = bridge
        env.addSignalListener(SignalListener { _, _ ->
            bridge.resize(size(Environment.ENV_LINES, 24), size(Environment.ENV_COLUMNS, 80))
        }, Signal.WINCH)

        thread(name = "ssh-pty-out", isDaemon = true) {
            val buffer = ByteArray(4096)
            runCatching {
                while (true) {
                    val n = bridge.read(buffer)
                    if (n <= 0) break
                    output.write(buffer, 0, n)
                    output.flush()
                }
            }
            finish(0)
        }
        thread(name = "ssh-pty-in", isDaemon = true) {
            val buffer = ByteArray(4096)
            runCatching {
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    bridge.write(buffer, n)
                }
            }
        }
    }

    private fun startProcess(initScript: File) {
        val files = context.filesDir.absolutePath
        val script = if (command == null) null else ". '${initScript.absolutePath}' >/dev/null 2>&1\n$command"
        try {
            val builder = ProcessBuilder(
                if (script == null) listOf("/system/bin/sh") else listOf("/system/bin/sh", "-c", script)
            ).directory(context.filesDir)
            builder.environment().apply {
                put("PATH", "$files/bin:$files/usr/git-exec:/system/bin:/system/xbin:/vendor/bin")
                put("HOME", files)
                put("APP_FILES_DIR", files)
                put("APP_LIB_DIR", context.applicationInfo.nativeLibraryDir)
                put("GIT_EXEC_PATH", context.applicationInfo.nativeLibraryDir)
                put("ENV", initScript.absolutePath)
            }
            val running = builder.start()
            process = running
            thread(name = "ssh-in", isDaemon = true) {
                runCatching {
                    running.outputStream.use { sink ->
                        val buffer = ByteArray(4096)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            sink.write(buffer, 0, n)
                            sink.flush()
                        }
                    }
                }
            }
            val out = pump(running.inputStream, output)
            val err = pump(running.errorStream, error)
            thread(name = "ssh-wait", isDaemon = true) {
                val code = runCatching { running.waitFor() }.getOrDefault(1)
                // Background children can keep the pipes open after the shell exits.
                out.join(2000)
                err.join(2000)
                finish(code)
            }
        } catch (e: Exception) {
            finish(1, e.message)
        }
    }

    private fun pump(from: InputStream, to: OutputStream) = thread(isDaemon = true) {
        val buffer = ByteArray(4096)
        runCatching {
            while (true) {
                val n = from.read(buffer)
                if (n < 0) break
                to.write(buffer, 0, n)
                to.flush()
            }
        }
    }

    private fun finish(code: Int, message: String? = null) {
        runCatching { output.flush(); error.flush() }
        exit?.onExit(code, message.orEmpty())
    }

    override fun destroy(channel: ChannelSession) {
        process?.destroy()
        pty?.close()
    }
}
