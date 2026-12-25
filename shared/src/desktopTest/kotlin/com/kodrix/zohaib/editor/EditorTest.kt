package com.kodrix.zohaib.editor

import com.kodrix.zohaib.editor.EditHistory.Step
import java.nio.file.Files
import kotlin.test.*

class EditorTest {
    private fun of(text: String, extension: String, type: TokenType) =
        Tokenizer.tokens(text, extension).filter { it.type == type }.map { text.substring(it.start, it.end) }

    @Test fun stringsAndCommentsDoNotMix() {
        val code = "val a = \"http://x\" // say \"hi\"\nval b = 1"
        assertEquals(listOf("\"http://x\""), of(code, "kt", TokenType.STRING))
        assertEquals(listOf("// say \"hi\""), of(code, "kt", TokenType.COMMENT))
        assertEquals(listOf("val", "val"), of(code, "kt", TokenType.KEYWORD))
    }

    @Test fun marksKeysTagsAndHeadings() {
        assertEquals(listOf("\"a\""), of("{\"a\": \"b\"}", "json", TokenType.PROPERTY))
        assertEquals(listOf("div", "div"), of("<div class=\"x\">t</div>", "html", TokenType.TAG))
        assertEquals(listOf("const"), of("<script>const a</script>", "html", TokenType.KEYWORD))
        assertEquals(listOf("# Title"), of("# Title\ntext", "md", TokenType.HEADING))
        assertEquals(emptyList(), of("a#b", "sh", TokenType.COMMENT))
    }

    /** Text is coloured while it is being typed, so every unfinished piece has to be safe. */
    @Test fun survivesHalfTypedCode() {
        val samples = mapOf(
            "js" to "const a = `x \${y} \\` // z\n/* open", "py" to "'''doc\n\\", "html" to "<!-- a --><a href='x\n<b><script>let a = '<", "css" to ".a { color: red; /* x",
            "md" to "# a\n```js\ncode\n```\n**b** [c](d) `e`", "json" to "{\"a\": [1.5e3, \"\\", "sh" to "echo \"\$a # b", "yaml" to "a: b # c\n- d: 'e", "xml" to "<?xml version=\"1.0\"?><a:b c"
        )
        for ((extension, text) in samples) for (end in 0..text.length) {
            var last = 0
            for (token in Tokenizer.tokens(text.substring(0, end), extension)) {
                assertTrue(token.start >= last && token.end in token.start + 1..end, "$extension at $end: $token")
                last = token.end
            }
        }
    }

    @Test fun undoTakesBackWords() {
        val history = EditHistory()
        var now = Step("", 0)
        fun type(text: String) = text.forEach { c -> val next = Step(now.text + c, now.cursor + 1); history.record(now, next); now = next }
        type("hello world")
        now = history.undo(now)!!
        assertEquals("hello ", now.text)
        val before = now
        now = history.undo(now)!!
        now = history.redo(now)!!
        assertEquals(before, now)
        type("x")
        assertFalse(history.canRedo)
        while (history.canUndo) now = history.undo(now)!!
        assertEquals("", now.text)
        assertNull(history.undo(now))
    }

    @Test fun openFilesComeBackWithTheirDrafts() {
        val store = Files.createTempFile("open", ".json").toFile()
        val open = OpenFiles(listOf(OpenFiles.Entry("/a.js", 3, "draft \"\n"), OpenFiles.Entry("/b.js")), 1)
        open.writeTo(store)
        assertEquals(open, OpenFiles.readFrom(store))
        store.writeText("{broken")
        assertEquals(OpenFiles(), OpenFiles.readFrom(store))
        store.delete()
    }
}
