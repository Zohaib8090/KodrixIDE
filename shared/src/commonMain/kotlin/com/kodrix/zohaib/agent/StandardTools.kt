package com.kodrix.zohaib.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The coding tools. Few on purpose: a model picks better from a short list. */
object StandardTools {
    private class SimpleTool(
        override val name: String,
        override val kind: ToolKind,
        override val description: String,
        override val parameters: JsonObject,
        private val label: (JsonObject) -> String,
        private val why: (JsonObject) -> String? = { null },
        private val run: suspend (JsonObject, ToolContext) -> String,
    ) : Tool {
        override fun reason(args: JsonObject) = why(args)
        override fun summary(args: JsonObject) = args.optionalString("project").let { p -> if (p.isEmpty() || kind == ToolKind.APP || kind == ToolKind.GRANT) label(args) else "[$p] ${label(args)}" }
        override suspend fun execute(args: JsonObject, context: ToolContext) = run(args, context)
    }

    private val path = Param("path", "string", "Path relative to the project root", true)
    private val project = Param("project", "string", "Only for another project opened in this session: its name")

    val all: List<Tool> = listOf(
        SimpleTool(
            "read_file", ToolKind.READ,
            "Read a text file. Each line starts with its number and a tab, which are not part of the file. Long files come in parts.",
            schema(path, Param("offset", "integer", "First line to read (from 1)"), Param("limit", "integer", "How many lines; default 1000"), project),
            { it.optionalString("path") },
            run = { a, c -> c.at(a).files.read(a.requireString("path"), a.optionalInt("offset", 1), a.optionalInt("limit", 1000).coerceIn(1, 3000)) },
        ),
        SimpleTool(
            "list_files", ToolKind.READ,
            "List a folder. Dependency, build and git folders are named but not opened.",
            schema(Param("path", "string", "Folder; default is the project root"), Param("depth", "integer", "Levels to go down; default 2"), project),
            { it.optionalString("path", ".") },
            run = { a, c -> c.at(a).files.list(a.optionalString("path", "."), a.optionalInt("depth", 2).coerceIn(1, 6)) },
        ),
        SimpleTool(
            "find_files", ToolKind.READ,
            "Find files by name, for example *.kt or src/**/*.test.ts.",
            schema(Param("glob", "string", "Pattern", true), project),
            { it.optionalString("glob") },
            run = { a, c -> c.at(a).files.find(a.requireString("glob")) },
        ),
        SimpleTool(
            "search", ToolKind.READ,
            "Search the text of the project's files with a regular expression. Returns path:line: text.",
            schema(
                Param("pattern", "string", "Regular expression", true),
                Param("glob", "string", "Only files matching this, e.g. *.py"),
                Param("path", "string", "Only this folder or file"),
                Param("ignore_case", "boolean", "Ignore upper and lower case"),
                project,
            ),
            { it.optionalString("pattern") },
            run = { a, c ->
                c.at(a).files.search(
                    a.requireString("pattern"),
                    a.optionalString("glob").ifEmpty { null },
                    a.optionalString("path").ifEmpty { null },
                    a.optionalBoolean("ignore_case"),
                )
            },
        ),
        SimpleTool(
            "edit_file", ToolKind.EDIT,
            "Replace text in a file you have read. old_string must match exactly one place, spaces included, without the line numbers. The result shows any syntax error it caused.",
            schema(
                path,
                Param("old_string", "string", "Text to replace", true),
                Param("new_string", "string", "New text", true),
                Param("replace_all", "boolean", "Replace every match"),
                project,
            ),
            { it.optionalString("path") },
            run = { a, c ->
                val p = a.requireString("path")
                c.at(a).files.edit(p, a.requireString("old_string"), a.requireString("new_string"), a.optionalBoolean("replace_all")) + syntax(p, c.at(a))
            },
        ),
        SimpleTool(
            "write_file", ToolKind.EDIT,
            "Create a file, or replace a whole file you have read. For a small change use edit_file.",
            schema(path, Param("content", "string", "The complete file", true), project),
            { it.optionalString("path") },
            run = { a, c ->
                val p = a.requireString("path")
                c.at(a).files.write(p, a.requireString("content")) + syntax(p, c.at(a))
            },
        ),
        SimpleTool(
            "delete_file", ToolKind.EDIT, "Delete one file.", schema(path, project),
            { it.optionalString("path") },
            run = { a, c -> c.at(a).files.delete(a.requireString("path")) },
        ),
        SimpleTool(
            "run_command", ToolKind.COMMAND,
            "Run a shell command in the project folder and get its output and exit code. Nobody can type answers, so use flags such as --yes. " +
                "Set background=true for something that keeps running, like a dev server; then use background_process to read or stop it.",
            schema(
                Param("command", "string", "The command", true),
                Param("timeout_seconds", "integer", "Limit; default 120, at most 1200"),
                Param("background", "boolean", "Keep it running and return at once"),
                project,
            ),
            { it.optionalString("command") },
            run = { a, c ->
                val cmd = a.requireString("command")
                if (a.optionalBoolean("background")) c.at(a).commands.start(cmd)
                else c.at(a).commands.run(cmd, a.optionalInt("timeout_seconds", 120).coerceIn(1, 1200) * 1000L, c.onOutput).forModel()
            },
        ),
        SimpleTool(
            "background_process", ToolKind.INTERNAL,
            "Read the new output of a background process, or stop it.",
            schema(Param("id", "integer", "Its number", true), Param("action", "string", "read or stop", true), project),
            { "${it.optionalString("action")} ${it.optionalString("id")}" },
            run = { a, c ->
                val id = a.optionalInt("id", 0)
                try {
                    if (a.optionalString("action") == "stop") c.at(a).commands.stop(id) else c.at(a).commands.read(id)
                } catch (e: IllegalArgumentException) {
                    throw ToolError("${e.message}. Running: ${c.at(a).commands.running().ifEmpty { "none" }}")
                }
            },
        ),
        SimpleTool(
            "update_plan", ToolKind.INTERNAL,
            "Show the user your plan and keep it current. Use it for work with three or more steps. Send the whole list each time, with one step in progress.",
            schema(
                Param("steps", "array", "The steps in order", true, buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("text", buildJsonObject { put("type", "string"); put("description", "What gets done") })
                        put("state", buildJsonObject { put("type", "string"); put("description", "todo, doing or done") })
                    })
                }),
            ),
            { "" },
            run = { a, c ->
                val steps = a.array("steps").mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val text = o.optionalString("text").trim()
                    if (text.isEmpty()) null else PlanStep(text, when (o.optionalString("state")) {
                        "done" -> PlanStep.State.DONE
                        "doing" -> PlanStep.State.DOING
                        else -> PlanStep.State.TODO
                    })
                }
                if (steps.isEmpty()) throw ToolError("steps is empty. Send a list of {text, state}.")
                c.setPlan(steps)
                "Plan updated."
            },
        ),
        SimpleTool(
            "ask_user", ToolKind.INTERNAL,
            "Ask the user one question, only when the answer changes what you build and no sensible default exists. Permission for commands is asked for by the app, not by you.",
            schema(
                Param("question", "string", "The question", true),
                Param("options", "array", "2 to 4 short answers, best first", false, buildJsonObject { put("type", "string") }),
            ),
            { it.optionalString("question") },
            run = { a, c -> "The user answered: " + c.ask(a.requireString("question"), a.array("options").mapNotNull { it.textOrNull() }.take(4)) },
        ),
        // What only this IDE can do
        SimpleTool(
            "packages", ToolKind.APP,
            "Kodrix's own package manager, the only way to add languages and command line programs to this device. " +
                "list: the languages and runtimes with their versions. search: every package that can be installed. " +
                "install: a language (such as python, java, rust) or any package by name. use: switch to another installed version. remove: delete one. " +
                "Packages of a project, such as npm modules, are installed with run_command instead.",
            schema(
                Param("action", "string", "list, search, install, use or remove", true),
                Param("name", "string", "Language, runtime or package; for search, the text"),
                Param("version", "string", "Only for use and remove, or to install one certain version"),
            ),
            { listOf("action", "name", "version").joinToString(" ") { n -> it.optionalString(n) }.trim() },
            { when (it.optionalString("action")) { "list", "search" -> null; "install" -> "it downloads and installs a program"; "remove" -> "it removes a program"; else -> "it changes which version this device uses" } },
            { a, c -> app(c).packages(a.requireString("action"), a.optionalString("name"), a.optionalString("version"), c.onOutput) },
        ),
        SimpleTool(
            "check_page", ToolKind.APP,
            "Load a page of a local dev server in a hidden browser and get its title, visible text, console messages and failed requests. Use it to see whether a web project really works. Start the server first.",
            schema(Param("url", "string", "http://localhost:PORT/path", true)),
            { it.optionalString("url") },
            { if (isLocal(it.optionalString("url"))) null else "it opens a page on the internet" },
            { a, c -> app(c).checkPage(a.requireString("url")) },
        ),
        SimpleTool(
            "open_preview", ToolKind.APP,
            "Show the user a running local page in the IDE's browser tab.",
            schema(Param("url", "string", "http://localhost:PORT/path", true)),
            { it.optionalString("url") },
            { if (isLocal(it.optionalString("url"))) null else "it opens a page on the internet" },
            { a, c -> app(c).openPreview(a.requireString("url")) },
        ),
        SimpleTool(
            "editor_problems", ToolKind.READ,
            "Errors that the editor's language server reports for one file.",
            schema(path, project),
            { it.optionalString("path") },
            run = { a, c ->
                when (val found = c.at(a).editorProblems(a.requireString("path"))) {
                    null -> "No language server is running for this kind of file. Use the project's own checks."
                    "" -> "No errors."
                    else -> found
                }
            },
        ),
        SimpleTool(
            "read_terminal", ToolKind.APP,
            "Read what the user's own terminal shows. Use it when they talk about something they see or ran there.",
            schema(), { "" },
            { "it shows the AI what is in your terminal" },
            { _, c -> app(c).terminal() },
        ),
        SimpleTool(
            "open_project", ToolKind.GRANT,
            "Ask the user to let this session work in another of their projects, or to create a new one. Afterwards pass its name as project to the file and command tools.",
            schema(Param("name", "string", "The project"), Param("create", "boolean", "Make a new, empty project with this name")),
            { it.optionalString("name") },
            { "this session could then read and change that project too" },
            { a, c ->
                val open = c.openProject ?: throw ToolError("Projects can't be opened here.")
                val p = open(a.requireString("name"), a.optionalBoolean("create"))
                "${p.name} is open. Pass project=\"${p.name}\" to work in it.\n" + p.files.list(".", 1)
            },
        ),
        SimpleTool(
            "list_projects", ToolKind.READ, "List the names of the user's projects in this IDE.", schema(), { "" },
            run = { _, c -> app(c).projectNames().joinToString("\n").ifEmpty { "There are no projects yet." } },
        ),
    )

    private fun app(c: ToolContext) = c.app ?: throw ToolError("This works only inside the Kodrix app.")

    internal fun isLocal(url: String): Boolean = Regex("^https?://(localhost|127\\.0\\.0\\.1|\\[::1])(:\\d+)?([/?#].*)?$", RegexOption.IGNORE_CASE).matches(url.trim())

    /** After an edit: what is wrong with the file now, so that a typo is fixed at once and not found at the end. */
    private suspend fun syntax(path: String, c: AgentProject): String {
        val f = c.files.resolve(path)
        if (f.extension.lowercase() == "json" && f.name != "tsconfig.json") {
            return try { kotlinx.serialization.json.Json.parseToJsonElement(f.readText()); "" } catch (e: Exception) {
                "\nWarning: this is not valid JSON now: ${e.message?.lineSequence()?.firstOrNull()}"
            }
        }
        val editor = c.editorProblems(path)
        if (!editor.isNullOrBlank()) return "\nThe editor reports:\n$editor"
        val cmd = ProjectChecks.syntaxCommand(f) ?: return ""
        val r = c.commands.run(cmd, 20_000)
        // Only a real syntax error counts: a language that isn't installed says nothing about the file.
        val isError = r.exitCode != 0 && r.output.contains("syntax", ignoreCase = true)
        return if (r.timedOut || !isError) "" else "\nSyntax check failed:\n${r.output.trim().takeLast(1_500)}"
    }
}
