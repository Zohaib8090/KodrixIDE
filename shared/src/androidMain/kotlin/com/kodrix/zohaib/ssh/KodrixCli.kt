package com.kodrix.zohaib.ssh

import com.kodrix.zohaib.bridge.BinaryManager
import kotlinx.coroutines.runBlocking
import java.io.PrintStream

/**
 * The `kodrix` command available over SSH: manages the app's downloadable runtimes
 * through the same [BinaryManager] the Runtimes screen uses.
 */
class KodrixCli(
    private val binaries: BinaryManager,
    /** Opens a file's language server and returns suggestions at an offset, as the editor does. */
    private val complete: suspend (java.io.File, Int?) -> List<String>,
) {
    private val usage = """
        kodrix list                     runtimes and versions
        kodrix search <text>            search all packages
        kodrix install <tool> [version] download, verify and activate a runtime
        kodrix package <name>           install any package by name
        kodrix use <tool> <version>     switch the active version
        kodrix remove <tool> <version>  delete an installed version
        kodrix complete <file> [offset] show the editor's suggestions for a file
    """.trimIndent()

    fun run(args: List<String>, out: PrintStream): Int = runBlocking {
        binaries.prepare()
        when (args.firstOrNull()) {
            "list" -> {
                binaries.syncVersions()
                binaries.availableVersions.value.forEach {
                    val flags = listOfNotNull(
                        "installed".takeIf { _ -> it.isInstalled },
                        "active".takeIf { _ -> it.isActive },
                        "unavailable".takeIf { _ -> it.isUnavailable },
                    ).joinToString(",")
                    out.println("${it.tool}\t${it.version}\t${it.label}\t$flags")
                }
                0
            }
            "search" -> {
                binaries.searchPackages(args.drop(1).joinToString(" "))
                    .forEach { out.println("${it.name}\t${it.version}\t${it.description}") }
                0
            }
            "install" -> {
                val tool = args.getOrNull(1) ?: return@runBlocking fail(out, usage)
                binaries.syncVersions()
                val wanted = args.getOrNull(2)
                val target = binaries.availableVersions.value.firstOrNull {
                    it.tool == tool && !it.isUnavailable && it.source != "bundled" && it.source != "installed" &&
                        (wanted == null || it.version == wanted)
                } ?: return@runBlocking fail(out, "No installable version of $tool. Try: kodrix list")
                out.println("Installing $tool ${target.version}...")
                binaries.install(target)
                report(out, tool, target.version)
            }
            "package" -> {
                val name = args.getOrNull(1) ?: return@runBlocking fail(out, usage)
                binaries.syncVersions()
                val pkg = binaries.searchPackages(name).firstOrNull { it.name == name }
                    ?: return@runBlocking fail(out, "No package called $name")
                out.println("Installing $name ${pkg.version}...")
                binaries.installPackage(pkg)
                report(out, binaries.toolIdForPackage(name), BinaryManager.versionKey(pkg.version))
            }
            "use" -> {
                val tool = args.getOrNull(1)
                val version = args.getOrNull(2)
                if (tool == null || version == null) return@runBlocking fail(out, usage)
                binaries.syncVersions()
                binaries.setActiveVersion(tool, version)
                out.println("$tool is now $version")
                0
            }
            "remove" -> {
                val tool = args.getOrNull(1)
                val version = args.getOrNull(2)
                if (tool == null || version == null) return@runBlocking fail(out, usage)
                binaries.uninstall(tool, version)
                out.println("Removed $tool $version")
                0
            }
            "complete" -> {
                val file = args.getOrNull(1)?.let { java.io.File(it) }
                if (file == null || !file.isFile) return@runBlocking fail(out, "No such file. Use a full path.")
                val items = complete(file, args.getOrNull(2)?.toIntOrNull())
                out.println("${items.size} suggestions")
                items.take(15).forEach { out.println(it) }
                if (items.isEmpty()) 1 else 0
            }
            else -> fail(out, usage)
        }
    }

    private fun report(out: PrintStream, tool: String, version: String): Int {
        val state = binaries.installStates.value[BinaryManager.installKey(tool, version)]
        if (state?.error != null) return fail(out, "Failed: ${state.error}")
        out.println("$tool $version: ${state?.stage ?: "done"}")
        return 0
    }

    private fun fail(out: PrintStream, message: String): Int {
        out.println(message)
        return 1
    }
}
