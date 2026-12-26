package com.kodrix.zohaib.lsp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive

/** The two things a language server connection can do. [LspClient] is the real one. */
interface LspConnection {
    /** Sends a request right away and suspends until the answer, or null after a timeout. */
    suspend fun sendRequest(method: String, params: JsonElement): JsonObject?
    fun sendNotification(method: String, params: JsonElement)
    fun stop()
}

/** `file://` address of a path, with spaces and other special characters encoded. */
fun fileUri(path: String): String = java.net.URI("file", "", path, null).toASCIIString()

/** The path behind a `file://` address, whichever way the server chose to encode it. */
fun pathOfUri(uri: String): String? = try {
    java.net.URI(uri).path
} catch (_: Exception) {
    uri.removePrefix("file://").takeIf { it.startsWith("/") }
}

/**
 * One running language server and the files it has open.
 *
 * Everything goes through a single queue, so the server sees messages in the order they
 * happened: a file is opened before it changes, and a completion request always follows the
 * text it is about. Quick typing is merged, because only the newest text is sent.
 */
class LspSession(
    private val connection: LspConnection,
    private val scope: CoroutineScope,
    /** How long a file may stay without any suggestion before it is opened again, for each time. */
    private val reopenAfterMs: List<Long> = listOf(5_000, 15_000, 45_000),
) {
    private class Document(val languageId: String, @Volatile var text: String) {
        var version = 0
        var sentText: String? = null
        @Volatile var openedAt = 0L
        @Volatile var suggested = false
        @Volatile var openedAgain = 0
    }

    private val json = Json { encodeDefaults = true; explicitNulls = false; ignoreUnknownKeys = true }
    private val documents = java.util.concurrent.ConcurrentHashMap<String, Document>()
    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)

    /** Characters after which this server wants to be asked for completions, such as `.`. */
    @Volatile var triggerCharacters: Set<Char> = emptySet()
        private set

    @Volatile var isReady = false
        private set

    val openPaths: Set<String> get() = documents.keys

    /** Greets the server and starts delivering. Returns an error message, or null when it is ready. */
    suspend fun start(rootPath: String, processId: Int?, afterwards: List<Pair<String, JsonElement>> = emptyList(), hasSettings: Boolean = false): String? {
        val answer = connection.sendRequest(
            "initialize",
            json.encodeToJsonElement(InitializeParams(
                processId = processId, rootUri = fileUri(rootPath),
                workspaceFolders = listOf(WorkspaceFolder(fileUri(rootPath), rootPath.substringAfterLast('/'))),
                capabilities = ClientCapabilities(workspace = WorkspaceCapabilities(configuration = hasSettings)),
            ))
        ) ?: return "it did not answer"
        (answer["error"] as? JsonObject)?.let { return it["message"]?.jsonPrimitive?.contentOrNull ?: "it refused to start" }

        val capabilities = (answer["result"] as? JsonObject)?.get("capabilities") as? JsonObject
        val completion = capabilities?.get("completionProvider") as? JsonObject
        triggerCharacters = (completion?.get("triggerCharacters") as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull?.singleOrNull() }.toSet()

        connection.sendNotification("initialized", JsonObject(emptyMap()))
        for ((method, params) in afterwards) connection.sendNotification(method, params)
        isReady = true
        scope.launch { for (action in queue) action() }
        return null
    }

    fun open(path: String, languageId: String, text: String) {
        val known = documents[path]
        if (known != null) {
            change(path, text)
            return
        }
        documents[path] = Document(languageId, text)
        queue.trySend { deliver(path) }
    }

    fun change(path: String, text: String) {
        val doc = documents[path] ?: return
        doc.text = text
        queue.trySend { deliver(path) }
    }

    fun saved(path: String) {
        if (!documents.containsKey(path)) return
        queue.trySend {
            deliver(path)
            connection.sendNotification(
                "textDocument/didSave", json.encodeToJsonElement(DidCloseTextDocumentParams(TextDocumentIdentifier(fileUri(path))))
            )
        }
    }

    fun close(path: String) {
        val doc = documents.remove(path) ?: return
        queue.trySend {
            if (doc.sentText != null) closeOnServer(path)
        }
    }

    private fun closeOnServer(path: String) = connection.sendNotification(
        "textDocument/didClose", json.encodeToJsonElement(DidCloseTextDocumentParams(TextDocumentIdentifier(fileUri(path))))
    )

    /** Suggestions at [offset] of [text], which becomes the server's copy first. */
    suspend fun complete(path: String, text: String, offset: Int): List<CompletionItem> {
        if (!documents.containsKey(path)) return emptyList()
        change(path, text)
        val typed = text.getOrNull(offset - 1)
        val context = if (typed != null && typed in triggerCharacters) CompletionContext(2, typed.toString()) else CompletionContext(1)
        val params = json.encodeToJsonElement(
            CompletionParams(TextDocumentIdentifier(fileUri(path)), TextPositions(text).positionAt(offset), context)
        )
        val answer = CompletableDeferred<JsonObject?>()
        queue.trySend {
            // Started here so the request leaves in its turn; waiting for the answer must not hold the queue.
            val request = scope.async(start = CoroutineStart.UNDISPATCHED) {
                connection.sendRequest("textDocument/completion", params)
            }
            scope.launch { answer.complete(runCatching { request.await() }.getOrNull()) }
        }
        val reply = answer.await()
        val items = parseCompletions(reply?.get("result"))
        val doc = documents[path] ?: return items
        if (items.isNotEmpty()) {
            doc.suggested = true
        } else if (reply != null && !doc.suggested && doc.openedAgain < reopenAfterMs.size && doc.openedAt > 0 &&
            (System.nanoTime() - doc.openedAt) / 1_000_000 > reopenAfterMs[doc.openedAgain]
        ) {
            // Some servers lose a file that is opened while they are still setting themselves up
            // (Intelephense, the first time). Nothing works in it until it is opened again.
            doc.openedAgain++
            queue.trySend {
                closeOnServer(path)
                doc.sentText = null
                deliver(path)
            }
        }
        return items
    }

    fun stop() {
        queue.close()
        documents.clear()
        connection.stop()
    }

    private fun parseCompletions(result: JsonElement?): List<CompletionItem> {
        val items = when (result) {
            is JsonObject -> result["items"] as? JsonArray
            is JsonArray -> result
            null, JsonNull -> null
            else -> null
        } ?: return emptyList()
        // One odd entry must not cost the user all the others.
        return items.mapNotNull { runCatching { json.decodeFromJsonElement(CompletionItem.serializer(), it) }.getOrNull() }
    }

    /** Sends what the server does not have yet: the whole file, or its newest text. */
    private fun deliver(path: String) {
        val doc = documents[path] ?: return
        val text = doc.text
        if (text == doc.sentText) return
        doc.version++
        if (doc.sentText == null) {
            doc.openedAt = System.nanoTime()
            connection.sendNotification(
                "textDocument/didOpen",
                json.encodeToJsonElement(DidOpenTextDocumentParams(TextDocumentItem(fileUri(path), doc.languageId, doc.version, text)))
            )
        } else {
            connection.sendNotification(
                "textDocument/didChange",
                json.encodeToJsonElement(
                    DidChangeTextDocumentParams(
                        VersionedTextDocumentIdentifier(fileUri(path), doc.version),
                        listOf(TextDocumentContentChangeEvent(text))
                    )
                )
            )
        }
        doc.sentText = text
    }
}
