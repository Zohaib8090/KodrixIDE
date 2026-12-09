package com.kodrix.zohaib.lsp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// Basic JSON-RPC 2.0 structures
data class JsonRpcRequest<T>(
    val jsonrpc: String = "2.0",
    val id: Int,
    val method: String,
    val params: T
)

data class JsonRpcNotification<T>(
    val jsonrpc: String = "2.0",
    val method: String,
    val params: T
)

data class JsonRpcResponse<T>(
    val jsonrpc: String = "2.0",
    val id: Int,
    val result: T?,
    val error: JsonRpcError? = null
)

data class JsonRpcError(
    val code: Int,
    val message: String,
    val data: Any? = null
)

// Initialize
@Serializable
data class InitializeParams(
    val processId: Int? = null,
    val rootUri: String? = null,
    val capabilities: ClientCapabilities = ClientCapabilities()
)

@Serializable
data class ClientCapabilities(
    val textDocument: TextDocumentClientCapabilities = TextDocumentClientCapabilities()
)

@Serializable
data class TextDocumentClientCapabilities(
    val synchronization: SynchronizationCapabilities = SynchronizationCapabilities(),
    val completion: CompletionCapabilities = CompletionCapabilities(),
    val publishDiagnostics: PublishDiagnosticsCapabilities = PublishDiagnosticsCapabilities(),
    val hover: HoverCapabilities = HoverCapabilities()
)

@Serializable
data class SynchronizationCapabilities(
    val didSave: Boolean = true
)

@Serializable
data class CompletionCapabilities(
    val completionItem: CompletionItemCapabilities = CompletionItemCapabilities(),
    val contextSupport: Boolean = true
)

@Serializable
data class CompletionItemCapabilities(
    val snippetSupport: Boolean = true,
    val commitCharactersSupport: Boolean = true
)

@Serializable
data class PublishDiagnosticsCapabilities(
    val relatedInformation: Boolean = true,
    val versionSupport: Boolean = false,
    val codeDescriptionSupport: Boolean = true
)

@Serializable
data class HoverCapabilities(
    val contentFormat: List<String> = listOf("plaintext")
)

// Document Sync
@Serializable
data class DidOpenTextDocumentParams(
    val textDocument: TextDocumentItem
)

@Serializable
data class TextDocumentItem(
    val uri: String,
    val languageId: String,
    val version: Int,
    val text: String
)

@Serializable
data class DidChangeTextDocumentParams(
    val textDocument: VersionedTextDocumentIdentifier,
    val contentChanges: List<TextDocumentContentChangeEvent>
)

@Serializable
data class VersionedTextDocumentIdentifier(
    val uri: String,
    val version: Int
)

@Serializable
data class TextDocumentContentChangeEvent(
    val text: String
)

// Diagnostics
@Serializable
data class PublishDiagnosticsParams(
    val uri: String,
    val diagnostics: List<Diagnostic>
)

@Serializable
data class Diagnostic(
    val range: Range,
    val severity: Int? = null,
    val code: JsonElement? = null, // servers send a string or a number
    val source: String? = null,
    val message: String
)

@Serializable
data class Range(
    val start: Position,
    val end: Position
)

@Serializable
data class Position(
    val line: Int,
    val character: Int
)

// Completion
@Serializable
data class CompletionContext(
    val triggerKind: Int, // 1=Invoked, 2=TriggerCharacter, 3=TriggerForIncompleteCompletions
    val triggerCharacter: String? = null
)

@Serializable
data class CompletionParams(
    val textDocument: TextDocumentIdentifier,
    val position: Position,
    val context: CompletionContext? = null
)

@Serializable
data class TextDocumentIdentifier(
    val uri: String
)

@Serializable
data class CompletionList(
    val isIncomplete: Boolean,
    val items: List<CompletionItem>
)

@Serializable
data class CompletionItem(
    val label: String,
    val kind: Int? = null,
    val detail: String? = null,
    val documentation: JsonElement? = null, // a string or a MarkupContent object
    val sortText: String? = null,
    val filterText: String? = null,
    val insertText: String? = null,
    val insertTextFormat: Int? = null, // 2 = snippet
    val textEdit: TextEdit? = null,
    val additionalTextEdits: List<TextEdit>? = null
)

@Serializable
data class TextEdit(
    val range: Range,
    val newText: String
)

@Serializable
data class MarkupContent(
    val kind: String,
    val value: String
)

// Hover
@Serializable
data class HoverParams(
    val textDocument: TextDocumentIdentifier,
    val position: Position
)

@Serializable
data class HoverResult(
    val contents: JsonElement? = null,
    val range: Range? = null
)

// Go-to-Definition
@Serializable
data class DefinitionParams(
    val textDocument: TextDocumentIdentifier,
    val position: Position
)

@Serializable
data class Location(
    val uri: String,
    val range: Range
)

// Code Actions
@Serializable
data class CodeActionParams(
    val textDocument: TextDocumentIdentifier,
    val range: Range,
    val context: CodeActionContext
)

@Serializable
data class CodeActionContext(
    val diagnostics: List<Diagnostic> = emptyList()
)

/** Turns an LSP snippet into plain text and says where the cursor belongs. */
fun expandSnippet(snippet: String): Pair<String, Int> {
    val out = StringBuilder()
    var cursor = -1
    var last = 0
    // $1, ${1}, ${1:default}, ${1|a,b|}; or an escaped character
    val token = Regex("""\\([$}\\,|])|\$(\d+)|\$\{(\d+)(?::([^{}]*)|\|([^,|}]*)[^}]*)?\}""")
    for (m in token.findAll(snippet)) {
        out.append(snippet, last, m.range.first)
        last = m.range.last + 1
        val escaped = m.groups[1]?.value
        if (escaped != null) {
            out.append(escaped)
            continue
        }
        val stop = m.groups[2]?.value ?: m.groups[3]?.value
        if (cursor < 0 && stop != "0") cursor = out.length
        if (cursor < 0 && !snippet.substring(last).contains('$')) cursor = out.length
        out.append(m.groups[4]?.value ?: m.groups[5]?.value ?: "")
    }
    out.append(snippet, last, snippet.length)
    return out.toString() to (if (cursor < 0) out.length else cursor)
}
