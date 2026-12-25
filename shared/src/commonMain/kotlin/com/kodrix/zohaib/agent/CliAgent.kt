package com.kodrix.zohaib.agent

import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * Another vendor's coding program, run as its vendor published it and signed in by the user in that
 * program's own way. It does the thinking and the tool work itself; Kodrix shows it and answers its
 * permission requests. Each program is one small implementation of this interface.
 */
interface CliAgent {
    val id: String
    val label: String

    /** Sends one message and returns when the program has finished answering it. */
    suspend fun turn(turn: CliTurn, events: CliEvents): CliResult
}

class CliTurn(
    val text: String,
    val folder: File,
    val mode: () -> AgentMode,
    /** The program's own id for this conversation, from an earlier [CliResult]. */
    val conversation: String? = null,
    val model: String? = null,
    /** Other project folders that the user let this session use. */
    val otherFolders: List<File> = emptyList(),
    /** What it should know about this device, added to its own instructions. */
    val notes: String = "",
)

class CliResult(val conversation: String?, val error: String? = null, val needsSignIn: Boolean = false, val usage: TokenUse? = null)

/** Tokens of one turn. [cached] is the part of [input] that was read from the provider's cache, which costs far less. */
data class TokenUse(val input: Long = 0, val cached: Long = 0, val output: Long = 0) {
    operator fun plus(o: TokenUse) = TokenUse(input + o.input, cached + o.cached, output + o.output)
}

enum class CliAnswer { YES, ALWAYS, NO }

interface CliEvents {
    fun textDelta(text: String) {}
    fun text(text: String) {}
    fun toolStarted(callId: String, tool: String, summary: String) {}
    fun toolFinished(callId: String, ok: Boolean, output: String) {}
    fun plan(steps: List<PlanStep>) {}
    /** The program is about to change this file itself. */
    fun beforeEdit(file: File) {}
    suspend fun approve(tool: String, summary: String, reason: String, args: JsonObject, canRemember: Boolean): CliAnswer
    suspend fun ask(question: String, options: List<String>): String
}
