package com.kodrix.zohaib.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException

/** What the session list needs to know. */
data class SessionInfo(
    val id: String,
    val title: String,
    /** The project the session was started in; empty for a chat without one. */
    val project: String,
    val updatedAt: Long,
)

/** Everything about a session that survives a restart. */
data class SavedSession(
    val info: SessionInfo,
    val mode: AgentMode = AgentMode.ASK,
    val provider: ActiveProvider? = null,
    /** Other projects the user let this session use. */
    val otherProjects: List<String> = emptyList(),
    val items: List<AgentItem> = emptyList(),
    val history: List<ChatMessage> = emptyList(),
    /** The ids that other vendors' programs gave this conversation. */
    val conversations: Map<String, String> = emptyMap(),
    val usage: TokenUse = TokenUse(),
    /** The instructions this chat began with. They stay the same, so that providers can reuse what they already read. */
    val instructions: String? = null,
)

/** One file per session: the first line for the list, the rest for the session itself. */
class SessionStore(private val dir: File) {
    fun list(): List<SessionInfo> = dir.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull { f ->
        try { info(parse(f.useLines { it.first() })) } catch (_: Exception) { null }
    }.sortedByDescending { it.updatedAt }

    fun load(id: String): SavedSession? = try {
        file(id).useLines { lines ->
            val i = lines.iterator()
            val info = info(parse(i.next()))
            val o = parse(i.next())
            SavedSession(
                info,
                AgentMode.values().firstOrNull { it.name == o["mode"].textOrNull() } ?: AgentMode.ASK,
                o["provider"].textOrNull()?.let { ActiveProvider(it, o["model"].textOrNull().orEmpty()) },
                o.array("projects").mapNotNull { it.textOrNull() },
                o.array("items").mapIndexedNotNull { n, e -> item(n.toLong(), e as? JsonObject ?: return@mapIndexedNotNull null) },
                complete(o.array("history").mapNotNull { message(it as? JsonObject ?: return@mapNotNull null) }),
                (o["conversations"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> v.textOrNull()?.let { k to it } }.toMap(),
                TokenUse(long(o["input"]), long(o["cached"]), long(o["output"])),
                o["instructions"].textOrNull(),
            )
        }
    } catch (_: Exception) { null }

    @Synchronized
    fun save(s: SavedSession) {
        dir.mkdirs()
        val head = buildJsonObject { put("id", s.info.id); put("title", s.info.title); put("project", s.info.project); put("updated", s.info.updatedAt) }
        val body = buildJsonObject {
            put("mode", s.mode.name)
            s.provider?.let { put("provider", it.id); put("model", it.model) }
            s.instructions?.let { put("instructions", it) }
            put("projects", buildJsonArray { s.otherProjects.forEach { add(it) } })
            put("conversations", buildJsonObject { s.conversations.forEach { (k, v) -> put(k, v) } })
            put("input", s.usage.input); put("cached", s.usage.cached); put("output", s.usage.output)
            put("items", buildJsonArray { s.items.takeLast(MAX_ITEMS).forEach { add(json(it)) } })
            put("history", buildJsonArray { s.history.forEach { add(json(it)) } })
        }
        // Written beside the old file and then swapped: Android can end the app at any moment.
        val next = File(dir, "${s.info.id}.new")
        next.writeText("$head\n$body\n")
        if (!next.renameTo(file(s.info.id))) throw IOException("The chat couldn't be saved")
    }

    @Synchronized
    fun delete(id: String) { file(id).delete() }

    private fun file(id: String): File {
        require(Regex("[A-Za-z0-9-]+").matches(id)) { "bad session id" }
        return File(dir, "$id.json")
    }

    private fun parse(line: String) = agentJson.parseToJsonElement(line) as JsonObject
    private fun long(e: JsonElement?) = e.textOrNull()?.toLongOrNull() ?: 0L
    private fun info(o: JsonObject) = SessionInfo(o["id"].textOrNull()!!, o["title"].textOrNull().orEmpty(), o["project"].textOrNull().orEmpty(), long(o["updated"]))

    private fun json(i: AgentItem) = buildJsonObject {
        when (i) {
            is AgentItem.User -> { put("is", "user"); put("text", i.text) }
            is AgentItem.Answer -> { put("is", "answer"); put("text", i.text) }
            is AgentItem.Notice -> { put("is", "notice"); put("text", i.text); put("error", i.isError) }
            is AgentItem.Step -> {
                put("is", "step"); put("call", i.callId); put("tool", i.tool); put("summary", i.summary)
                put("ok", i.state == AgentItem.Step.State.OK); put("output", i.output.takeLast(MAX_OUTPUT))
            }
        }
    }

    private fun item(id: Long, o: JsonObject): AgentItem? = when (o["is"].textOrNull()) {
        "user" -> AgentItem.User(id, o["text"].textOrNull().orEmpty())
        "answer" -> AgentItem.Answer(id, o["text"].textOrNull().orEmpty())
        "notice" -> AgentItem.Notice(id, o["text"].textOrNull().orEmpty(), o.optionalBoolean("error"))
        "step" -> AgentItem.Step(
            id, o["call"].textOrNull().orEmpty(), o["tool"].textOrNull().orEmpty(), o["summary"].textOrNull().orEmpty(),
            if (o.optionalBoolean("ok")) AgentItem.Step.State.OK else AgentItem.Step.State.FAILED, o["output"].textOrNull().orEmpty(),
        )
        else -> null
    }

    private fun json(m: ChatMessage) = buildJsonObject {
        put("role", m.role)
        m.content?.let { put("content", it) }
        m.toolCallId?.let { put("for", it) }
        m.name?.let { put("name", it) }
        m.raw?.let { put("raw", it) }
        if (m.toolCalls.isNotEmpty()) put("calls", buildJsonArray {
            m.toolCalls.forEach { c -> add(buildJsonObject { put("id", c.id); put("name", c.name); put("arguments", c.arguments); c.extra?.let { put("extra", it) } }) }
        })
    }

    private fun message(o: JsonObject): ChatMessage? {
        val calls = o.array("calls").mapNotNull { e ->
            val c = e as? JsonObject ?: return@mapNotNull null
            ToolCall(c["id"].textOrNull().orEmpty(), c["name"].textOrNull().orEmpty(), c["arguments"].textOrNull().orEmpty(), c["extra"] as? JsonObject)
        }
        return ChatMessage(o["role"].textOrNull() ?: return null, o["content"].textOrNull(), o["for"].textOrNull(), o["name"].textOrNull(), calls, o["raw"] as? JsonArray)
    }

    companion object {
        private const val MAX_ITEMS = 500
        private const val MAX_OUTPUT = 4_000

        /** Providers refuse a call without a result, which is what a chat holds when the app was ended during a step. */
        internal fun complete(history: List<ChatMessage>): List<ChatMessage> {
            val out = mutableListOf<ChatMessage>()
            var open = emptyList<ToolCall>()
            fun close() { open.forEach { out.add(ChatMessage("tool", "Not finished: the app was closed here.", toolCallId = it.id, name = it.name)) }; open = emptyList() }
            for (m in history) {
                if (m.role == "tool") {
                    if (open.none { it.id == m.toolCallId }) continue
                    open = open.filter { it.id != m.toolCallId }
                } else { close(); open = m.toolCalls }
                out.add(m)
            }
            close()
            return out
        }
    }
}
