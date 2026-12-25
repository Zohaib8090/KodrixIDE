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
        private val run: suspend (JsonObject, ToolContext) -> String,
    ) : Tool {
        override fun summary(args: JsonObject) = label(args)
        override suspend fun execute(args: JsonObject, context: ToolContext) = run(args, context)
    }

    private val path = Param("path", "string", "Path relative to the project root", true)

    val all: List<Tool> = listOf(
        SimpleTool(
            "read_file", ToolKind.READ,
            "Read a text file. Each line starts with its number and a tab, which are not part of the file. Long files come in parts.",
            schema(path, Param("offset", "integer", "First line to read (from 1)"), Param("limit", "integer", "How many lines; default 1000")),
            { it.optionalString("path") },
            { a, c -> c.files.read(a.requireString("path"), a.optionalInt("offset", 1), a.optionalInt("limit", 1000).coerceIn(1, 3000)) },
        ),
        SimpleTool(
            "list_files", ToolKind.READ,
            "List a folder. Dependency, build and git folders are named but not opened.",
            schema(Param("path", "string", "Folder; default is the project root"), Param("depth", "integer", "Levels to go down; default 2")),
            { it.optionalString("path", ".") },
            { a, c -> c.files.list(a.optionalString("path", "."), a.optionalInt("depth", 2).coerceIn(1, 6)) },
        ),
        SimpleTool(
            "find_files", ToolKind.READ,
            "Find files by name, for example *.kt or src/**/*.test.ts.",
            schema(Param("glob", "string", "Pattern", true)),
            { it.optionalString("glob") },
            { a, c -> c.files.find(a.requireString("glob")) },
        ),
        SimpleTool(
            "search", ToolKind.READ,
            "Search the text of the project's files with a regular expression. Returns path:line: text.",
            schema(
                Param("pattern", "string", "Regular expression", true),
                Param("glob", "string", "Only files matching this, e.g. *.py"),
                Param("path", "string", "Only this folder or file"),
                Param("ignore_case", "boolean", "Ignore upper and lower case"),
            ),
            { it.optionalString("pattern") },
            { a, c ->
                c.files.search(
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
            ),
            { it.optionalString("path") },
            { a, c ->
                val p = a.requireString("path")
                c.files.edit(p, a.requireString("old_string"), a.requireString("new_string"), a.optionalBoolean("replace_all")) + syntax(p, c)
            },
        ),
        SimpleTool(
            "write_file", ToolKind.EDIT,
            "Create a file, or replace a whole file you have read. For a small change use edit_file.",
            schema(path, Param("content", "string", "The complete file", true)),
            { it.optionalString("path") },
            { a, c ->
                val p = a.requireString("path")
                c.files.write(p, a.requireString("content")) + syntax(p, c)
            },
        ),
        SimpleTool(
            "delete_file", ToolKind.EDIT, "Delete one file.", schema(path),
            { it.optionalString("path") },
            { a, c -> c.files.delete(a.requireString("path")) },
        ),
        SimpleTool(
            "run_command", ToolKind.COMMAND,
            "Run a shell command in the project folder and get its output and exit code. Nobody can type answers, so use flags such as --yes. " +
                "Set background=true for something that keeps running, like a dev server; then use background_process to read or stop it.",
            schema(
                Param("command", "string", "The command", true),
                Param("timeout_seconds", "integer", "Limit; default 120, at most 1200"),
                Param("background", "boolean", "Keep it running and return at once"),
            ),
            { it.optionalString("command") },
            { a, c ->
                val cmd = a.requireString("command")
                if (a.optionalBoolean("background")) c.commands.start(cmd)
                else c.commands.run(cmd, a.optionalInt("timeout_seconds", 120).coerceIn(1, 1200) * 1000L, c.onOutput).forModel()
            },
        ),
        SimpleTool(
            "background_process", ToolKind.INTERNAL,
            "Read the new output of a background process, or stop it.",
            schema(Param("id", "integer", "Its number", true), Param("action", "string", "read or stop", true)),
            { "${it.optionalString("action")} ${it.optionalString("id")}" },
            { a, c ->
                val id = a.optionalInt("id", 0)
                try {
                    if (a.optionalString("action") == "stop") c.commands.stop(id) else c.commands.read(id)
                } catch (e: IllegalArgumentException) {
                    throw ToolError("${e.message}. Running: ${c.commands.running().ifEmpty { "none" }}")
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
            { a, c ->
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
            { a, c -> "The user answered: " + c.ask(a.requireString("question"), a.array("options").mapNotNull { it.textOrNull() }.take(4)) },
        ),
    )

    /** After an edit: what is wrong with the file now, so that a typo is fixed at once and not found at the end. */
    private suspend fun syntax(path: String, c: ToolContext): String {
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
