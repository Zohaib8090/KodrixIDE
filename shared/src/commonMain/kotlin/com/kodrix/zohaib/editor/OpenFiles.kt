package com.kodrix.zohaib.editor

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** The files open in the editor, kept so that they come back after Android stops the app. */
@Serializable
data class OpenFiles(val files: List<Entry> = emptyList(), val active: Int = -1) {
    /** [draft] is the text when it was not saved yet. */
    @Serializable
    data class Entry(val path: String, val cursor: Int = 0, val draft: String? = null)

    fun writeTo(store: File) {
        // Written beside it first: a half-written file would lose the drafts.
        val next = File(store.path + ".new")
        next.writeText(json.encodeToString(this))
        if (!next.renameTo(store)) {
            store.delete()
            next.renameTo(store)
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun readFrom(store: File): OpenFiles = try {
            if (store.isFile) json.decodeFromString(store.readText()) else OpenFiles()
        } catch (_: Exception) {
            OpenFiles()
        }
    }
}
