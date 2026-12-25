package com.kodrix.zohaib.lsp

/** Line starts of a text, for turning offsets into line and column and back. */
class TextPositions(private val text: String) {
    private val starts: IntArray = run {
        var count = 1
        for (c in text) if (c == '\n') count++
        val result = IntArray(count)
        var line = 1
        for (i in text.indices) if (text[i] == '\n') result[line++] = i + 1
        result
    }

    val lineCount: Int get() = starts.size

    fun offsetAt(line: Int, character: Int): Int {
        if (line < 0) return 0
        if (line >= starts.size) return text.length
        val end = if (line + 1 < starts.size) starts[line + 1] - 1 else text.length
        return (starts[line] + character.coerceAtLeast(0)).coerceAtMost(end)
    }

    fun positionAt(offset: Int): Position {
        val at = offset.coerceIn(0, text.length)
        val found = starts.binarySearch(at)
        val line = if (found >= 0) found else -found - 2
        return Position(line, at - starts[line])
    }
}

private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'

/** Where the word that ends at [offset] begins. */
fun wordStart(text: String, offset: Int): Int {
    var start = offset.coerceIn(0, text.length)
    while (start > 0 && isWordChar(text[start - 1])) start--
    return start
}

/** The answer to one completion request, and the place it was asked for. */
data class CompletionAnswer(val path: String, val offset: Int, val items: List<CompletionItem>)

/** True when the typing since [answer] still belongs to the word it was asked for. */
fun stillApplies(answer: CompletionAnswer, path: String, text: String, offset: Int): Boolean =
    answer.path == path && answer.offset <= text.length && offset in 0..text.length &&
        wordStart(text, offset) == wordStart(text, answer.offset)

/**
 * [items] that fit what has been typed of the word, best first: names starting with it, then
 * names holding it, then names with its letters in order. The server's own order breaks ties.
 */
fun matchingCompletions(items: List<CompletionItem>, typed: String, limit: Int = 50): List<CompletionItem> {
    fun rank(item: CompletionItem): Int {
        val name = (item.filterText ?: item.label).trimStart('.', ' ', '•', '"', '\'', '<', '@', '#', '-')
        return when {
            typed.isEmpty() || name.startsWith(typed) -> 0
            name.startsWith(typed, ignoreCase = true) -> 1
            name.contains(typed, ignoreCase = true) -> 2
            hasInOrder(name, typed) -> 3
            else -> -1
        }
    }
    return items.map { it to rank(it) }
        .filter { it.second >= 0 }
        .sortedWith(compareBy({ it.second }, { it.first.sortText ?: it.first.label }))
        .take(limit)
        .map { it.first }
}

private fun hasInOrder(name: String, typed: String): Boolean {
    var at = 0
    for (c in name) if (at < typed.length && c.equals(typed[at], ignoreCase = true)) at++
    return at == typed.length
}

/**
 * Puts [item] into [text] and returns the new text and cursor. [askedAt] is where the cursor was
 * when the server answered: anything typed since then is part of the word being replaced. Extra
 * edits, such as an added import line, are applied as well.
 */
fun insertCompletion(text: String, cursor: Int, item: CompletionItem, askedAt: Int): Pair<String, Int> {
    val positions = TextPositions(text)
    val edit = item.textEdit
    val source = edit?.newText ?: item.insertText ?: item.label
    val (inserted, caret) = if (item.insertTextFormat == 2) expandSnippet(source) else source to source.length

    val start: Int
    val end: Int
    if (edit != null) {
        start = positions.offsetAt(edit.range.start.line, edit.range.start.character).coerceAtMost(cursor)
        val typedSince = cursor - askedAt
        end = (positions.offsetAt(edit.range.end.line, edit.range.end.character) + typedSince).coerceIn(cursor, text.length)
    } else {
        start = wordStart(text, cursor)
        end = cursor
    }

    var result = text.substring(0, start) + inserted + text.substring(end)
    var newCursor = start + caret
    // From the bottom up, so earlier positions stay right.
    item.additionalTextEdits.orEmpty()
        .map { Triple(positions.offsetAt(it.range.start.line, it.range.start.character), positions.offsetAt(it.range.end.line, it.range.end.character), it.newText) }
        .filter { it.second <= start } // edits after the cursor would need shifted positions, and servers add imports above
        .sortedByDescending { it.first }
        .forEach { (from, to, added) ->
            result = result.substring(0, from) + added + result.substring(to)
            newCursor += added.length - (to - from)
        }
    return result to newCursor
}

/** What to put at the start of the line after [previousLine] when Enter is pressed. */
fun indentAfter(previousLine: String, extension: String): String {
    val indent = previousLine.takeWhile { it == ' ' || it == '\t' }
    val line = previousLine.trim()
    val opensTag = extension.lowercase() in TAG_LANGUAGES && line.endsWith(">") && !line.endsWith("/>") && !line.endsWith("-->") &&
        !line.endsWith("=>") && OPEN_TAG.find(line)?.let { it.groupValues[1].lowercase() !in VOID_TAGS } == true
    val opensBlock = line.endsWith("{") || line.endsWith("[") || line.endsWith("(") || opensTag ||
        (line.endsWith(":") && extension.lowercase() in COLON_LANGUAGES)
    if (!opensBlock) return indent
    return indent + if (indent.endsWith('\t')) "\t" else "    "
}

private val COLON_LANGUAGES = setOf("py", "pyw", "yaml", "yml")
private val TAG_LANGUAGES = setOf("html", "htm", "xml", "svg", "vue", "jsx", "tsx", "svelte")
private val VOID_TAGS = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr")
/** The line's last tag, when it is an opening one. */
private val OPEN_TAG = Regex("<([A-Za-z][\\w.-]*)(?:\\s[^<]*)?>$")
