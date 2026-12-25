package com.kodrix.zohaib.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** APP is something the IDE itself does; GRANT gives the session more reach, so it asks in every mode. */
enum class ToolKind { READ, EDIT, COMMAND, INTERNAL, APP, GRANT }

/** What a tool can reach while it runs: the projects the user opened for this session, and the IDE. */
class ToolContext(
    private val home: AgentProject?,
    val ask: suspend (question: String, options: List<String>) -> String,
    val setPlan: (List<PlanStep>) -> Unit,
    /** Projects that were added to the session later. */
    private val others: () -> List<AgentProject> = { emptyList() },
    val app: KodrixApp? = null,
    /** Adds a project to the session; the user has said yes by then. */
    val openProject: (suspend (name: String, create: Boolean) -> AgentProject)? = null,
    val onOutput: (String) -> Unit = {},
) {
    val projects: List<AgentProject> get() = listOfNotNull(home) + others()

    /** The project a call is about: the one it names, or the session's own. */
    fun at(args: JsonObject): AgentProject = at(args.optionalString("project"))

    fun at(name: String): AgentProject {
        val open = projects
        if (name.isEmpty()) return open.firstOrNull() ?: throw ToolError("No project is open in this session. Use open_project first.")
        return open.firstOrNull { it.name == name } ?: throw ToolError("The project $name isn't open in this session. Open: ${open.joinToString { it.name }.ifEmpty { "none" }}. Use open_project to ask for it.")
    }

    fun withOutput(sink: (String) -> Unit) = ToolContext(home, ask, setPlan, others, app, openProject, sink)
}

data class PlanStep(val text: String, val state: State) {
    enum class State { TODO, DOING, DONE }
}

interface Tool {
    val name: String
    val description: String
    val parameters: JsonObject
    val kind: ToolKind
    /** One short line for the step list, such as the file or the command. */
    fun summary(args: JsonObject): String
    /** For APP and GRANT: why this call needs the user, or null when it only looks. */
    fun reason(args: JsonObject): String? = null
    /** Returns text for the model. Throw [ToolError] for a failure that it can act on. */
    suspend fun execute(args: JsonObject, context: ToolContext): String

    fun definition() = ToolDefinition(name, description, parameters)
}

fun JsonObject.requireString(name: String): String =
    this[name].textOrNull() ?: this[name]?.toString()?.takeIf { it != "null" } ?: throw ToolError("Missing argument: $name")

fun JsonObject.optionalString(name: String, default: String = ""): String = this[name].textOrNull() ?: default

fun JsonObject.optionalInt(name: String, default: Int): Int = this[name].textOrNull()?.toDoubleOrNull()?.toInt() ?: default

fun JsonObject.optionalBoolean(name: String): Boolean = this[name].textOrNull()?.lowercase() == "true"

/** (name, JSON type, description, required) */
data class Param(val name: String, val type: String, val description: String, val required: Boolean = false, val items: JsonObject? = null)

fun schema(vararg params: Param): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", buildJsonObject {
        params.forEach { p ->
            put(p.name, buildJsonObject {
                put("type", p.type)
                put("description", p.description)
                p.items?.let { put("items", it) }
            })
        }
    })
    val required = params.filter { it.required }
    if (required.isNotEmpty()) put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it.name)) } })
}

internal fun JsonObject.array(name: String): JsonArray = this[name] as? JsonArray ?: JsonArray(emptyList())
