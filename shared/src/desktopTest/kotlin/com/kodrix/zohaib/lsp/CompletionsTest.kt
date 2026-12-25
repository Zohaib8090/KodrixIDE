package com.kodrix.zohaib.lsp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompletionsTest {
    private fun item(label: String, sort: String? = null) = CompletionItem(label = label, sortText = sort)
    private fun range(line: Int, from: Int, to: Int) = Range(Position(line, from), Position(line, to))

    @Test fun positionsGoThereAndBack() {
        val text = "one\ntwo\n\nlast"
        val positions = TextPositions(text)
        assertEquals(4, positions.lineCount)
        for (offset in 0..text.length) {
            val at = positions.positionAt(offset)
            assertEquals(offset, positions.offsetAt(at.line, at.character))
        }
        assertEquals(3, positions.offsetAt(0, 99), "past the end of a line stays on that line")
        assertEquals(text.length, positions.offsetAt(99, 0))
    }

    @Test fun oldAnswersFollowTheSameWordOnly() {
        val answer = CompletionAnswer("/a.js", 5, emptyList())
        assertTrue(stillApplies(answer, "/a.js", "x.con", 5))
        assertTrue(stillApplies(answer, "/a.js", "x.console", 9))
        assertFalse(stillApplies(answer, "/a.js", "x.con(", 6))
        assertFalse(stillApplies(answer, "/b.js", "x.con", 5))
    }

    @Test fun bestMatchesComeFirst() {
        val items = listOf(item("reload"), item("clog"), item("Log"), item("log"), item("other"))
        assertEquals(listOf("log", "Log", "clog"), matchingCompletions(items, "log").map { it.label })
        assertEquals(listOf("b", "a"), matchingCompletions(listOf(item("a", "2"), item("b", "1")), "").map { it.label })
    }

    @Test fun replacesTheTypedWord() {
        assertEquals("console.log;" to 11, insertCompletion("console.lo;", 10, item("log"), 10))
    }

    @Test fun keepsLettersTypedAfterTheAnswer() {
        val edit = item("console").copy(textEdit = TextEdit(range(0, 0, 3), "console"))
        assertEquals("console" to 7, insertCompletion("conso", 5, edit, 3))
    }

    @Test fun addsTheImportAndMovesTheCursor() {
        val withImport = item("useState").copy(
            textEdit = TextEdit(range(1, 0, 3), "useState"),
            additionalTextEdits = listOf(TextEdit(range(0, 0, 0), "import { useState } from 'react';\n"))
        )
        val (text, cursor) = insertCompletion("// top\nuse", 10, withImport, 10)
        assertEquals("import { useState } from 'react';\n// top\nuseState", text)
        assertEquals(text.length, cursor)
    }

    @Test fun snippetsBecomePlainText() {
        val snippet = item("for").copy(insertText = "for (\${1:item} of \$2) {\n\t\$0\n}", insertTextFormat = 2)
        val (text, cursor) = insertCompletion("for", 3, snippet, 3)
        assertFalse('$' in text, text)
        assertTrue(text.startsWith("for (item of "), text)
        assertTrue(cursor in 4..text.length)
    }

    @Test fun enterIndentsAfterABlockOpens() {
        assertEquals("    ", indentAfter("function a() {", "js"))
        assertEquals("        ", indentAfter("    if x:", "py"))
        assertEquals("  ", indentAfter("  a: 1", "yaml"))
        assertEquals("    ", indentAfter("<div class=\"a\">", "html"))
        assertEquals("", indentAfter("<br>", "html"))
        assertEquals("", indentAfter("<p>text</p>", "html"))
        assertEquals("", indentAfter("const a = 1 > 0", "js"))
    }
}
