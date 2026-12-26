package com.kodrix.zohaib.run

/**
 * Finds the pieces of a file that can be run on their own, and turns such a piece into a program.
 *
 * What counts as a piece: a program's main function, a cell between `%%` comments, a fenced block
 * in Markdown, whatever is selected, or the paragraph of code around the cursor.
 */
object CodeBlocks {

    /** A place in the file that gets a run mark. [line] counts from 0. */
    data class Block(val line: Int, val kind: Kind, val start: Int, val end: Int, val extension: String)

    enum class Kind { MAIN, CELL, FENCE }

    private val mains = mapOf(
        "c" to Regex("""^\s*(int|void)\s+main\s*\("""),
        "cpp" to Regex("""^\s*(int|void|auto)\s+main\s*\("""),
        "rs" to Regex("""^\s*(pub\s+)?(async\s+)?fn\s+main\s*\("""),
        "go" to Regex("""^func\s+main\s*\("""),
        "java" to Regex("""^\s*(public\s+)?static\s+void\s+main\s*\("""),
        "kt" to Regex("""^\s*(suspend\s+)?fun\s+main\s*\("""),
        "dart" to Regex("""^\s*(void|Future<void>|Future)?\s*main\s*\("""),
        "zig" to Regex("""^\s*pub\s+fn\s+main\s*\("""),
        "py" to Regex("""^if\s+__name__\s*=="""),
        "hs" to Regex("""^main\s*="""),
    )

    private val cell = Regex("""^\s*(#|//|--|%)\s*%%.*$""")
    private val fence = Regex("""^\s*(```+|~~~+)\s*([A-Za-z0-9+#]*).*$""")

    private val fenceNames = mapOf(
        "javascript" to "js", "node" to "js", "typescript" to "ts", "python" to "py", "python3" to "py",
        "bash" to "sh", "shell" to "sh", "zsh" to "sh", "c++" to "cpp", "rust" to "rs", "golang" to "go",
        "ruby" to "rb", "perl" to "pl", "kotlin" to "kt", "haskell" to "hs", "elixir" to "exs", "crystal" to "cr",
    )

    /** Files that differ only in name, such as .cc and .cpp, are treated alike. */
    fun normal(extension: String): String = when (val e = extension.lowercase()) {
        "cc", "cxx" -> "cpp"
        "mjs", "cjs" -> "js"
        "mts", "cts" -> "ts"
        "bash" -> "sh"
        "pyw" -> "py"
        "ex" -> "exs"
        "markdown" -> "md"
        else -> e
    }

    fun find(text: String, extension: String): List<Block> {
        val ext = normal(extension)
        if (ext == "md") return fences(text)
        if (!Runner.canRun(ext)) return emptyList()
        val found = mutableListOf<Block>()
        var openCell: Pair<Int, Int>? = null
        fun closeCell(end: Int) {
            openCell?.let { (line, start) -> if (text.substring(start, end).isNotBlank()) found += Block(line, Kind.CELL, start, end, ext) }
        }
        eachLine(text) { number, start, line ->
            if (cell.matches(line)) {
                closeCell(start)
                openCell = number to minOf(start + line.length + 1, text.length)
            } else if (mains[ext]?.containsMatchIn(line) == true && found.none { it.kind == Kind.MAIN }) {
                found += Block(number, Kind.MAIN, 0, text.length, ext)
            }
        }
        closeCell(text.length)
        return found.sortedBy { it.line }
    }

    private fun fences(text: String): List<Block> {
        val found = mutableListOf<Block>()
        var mark: String? = null
        var line0 = 0
        var from = 0
        var ext = ""
        eachLine(text) { number, start, line ->
            val m = fence.find(line)
            val open = mark
            if (open == null) {
                if (m != null) {
                    mark = m.groupValues[1]
                    line0 = number
                    from = minOf(start + line.length + 1, text.length)
                    val name = m.groupValues[2].lowercase()
                    ext = normal(fenceNames[name] ?: name)
                }
            } else if (m != null && m.groupValues[1].startsWith(open) && m.groupValues[2].isEmpty()) {
                if (Runner.canRun(ext) && text.substring(from, start).isNotBlank()) found += Block(line0, Kind.FENCE, from, start, ext)
                mark = null
            }
        }
        return found
    }

    /**
     * The paragraph of code around [cursor]: from a line that is not indented, after an empty line,
     * up to the next such place. A function with empty lines in it stays whole.
     */
    fun around(text: String, cursor: Int): IntRange? {
        class Line(val start: Int, val end: Int, val content: String) {
            val opens get() = content.isNotBlank() && !content[0].isWhitespace() && content[0] !in "})]"
        }
        val lines = mutableListOf<Line>()
        eachLine(text) { _, start, line -> lines += Line(start, start + line.length, line) }
        fun startsBlock(i: Int) = lines[i].opens && (i == 0 || lines[i - 1].content.isBlank())
        val at = lines.indexOfLast { it.start <= cursor }
        if (at < 0) return null
        var first = at
        while (first > 0 && !startsBlock(first)) first--
        if (!startsBlock(first) && lines[first].content.isBlank()) return null
        var last = first
        while (last + 1 < lines.size && !startsBlock(last + 1)) last++
        while (last > first && lines[last].content.isBlank()) last--
        // The cursor may stand on the empty lines after the block.
        return lines[first].start until lines[last].end
    }

    /**
     * A program that runs [text] between [start] and [end]. The file's own imports come first, and
     * languages that only run a main function get one around the code.
     */
    fun program(text: String, start: Int, end: Int, extension: String): String {
        val ext = normal(extension)
        val code = dedent(text.substring(start, end)).trimEnd() + "\n"
        val rest = text.substring(0, start) + "\n" + text.substring(end)
        val imports = importsOf(rest, ext).filter { it.trim() !in code }

        fun joined(vararg parts: String) = parts.filter { it.isNotBlank() }.joinToString("\n") { it.trimEnd() } + "\n"
        val head = imports.joinToString("\n")
        fun inMain(open: String, close: String = "}") = open + "\n" + code.trimEnd().prependIndent("    ") + "\n" + close
        val hasMain = mains[ext]?.let { main -> code.lineSequence().any { main.containsMatchIn(it) } } == true

        return when (ext) {
            "c", "cpp" -> when {
                hasMain -> joined(head, code)
                cFunction.containsMatchIn(code) -> joined(head, code, "int main(void) { return 0; }")
                else -> {
                    val standard = if (ext == "c") listOf("#include <stdio.h>") else listOf("#include <iostream>")
                    joined((standard + imports).distinct().joinToString("\n"), inMain("int main(void) {", "    return 0;\n}"))
                }
            }
            "rs" -> when {
                hasMain -> joined(head, code)
                Regex("""^(pub |struct |enum |impl |trait |mod |fn |#\[)""").containsMatchIn(code) -> joined("#![allow(unused)]", head, code, "fn main() {}")
                else -> joined("#![allow(unused)]", head, inMain("fn main() {"))
            }
            "go" -> {
                val used = goImports(rest).filter { spec -> Regex("""\b${Regex.escape(goName(spec))}\.""").containsMatchIn(code) && spec !in code }
                val block = if (used.isEmpty()) "" else used.joinToString("\n", "import (\n", "\n)") { "    $it" }
                when {
                    Regex("""(?m)^package\s""").containsMatchIn(code) -> code
                    hasMain -> joined("package main", block, code)
                    Regex("""^(func|type)\s""").containsMatchIn(code) -> joined("package main", block, code, "func main() {}")
                    else -> joined("package main", block, inMain("func main() {"))
                }
            }
            "java" -> when {
                Regex("""\b(class|record|interface|enum)\s+\w+""").containsMatchIn(code) -> joined(head, code)
                hasMain -> joined(head, "class Block {", code.prependIndent("    "), "}")
                else -> joined(head, "class Block {", inMain("    public static void main(String[] args) throws Exception {", "    }"), "}")
            }
            "kt" -> when {
                hasMain -> joined(head, code)
                Regex("""^(fun|class|data class|object|interface|enum class)\s""").containsMatchIn(code) -> joined(head, code, "fun main() {}")
                else -> joined(head, inMain("fun main() {"))
            }
            "dart" -> if (hasMain) joined(head, code) else joined(head, inMain("void main() async {"))
            "zig" -> if (hasMain) joined(head, code)
                else joined(if (imports.any { "@import(\"std\")" in it }) head else joined("const std = @import(\"std\");", head), inMain("pub fn main() !void {"))
            "hs" -> when {
                hasMain -> joined(head, code)
                Regex("""(?m)^\w[\w' ]*(::|=)""").containsMatchIn(code) -> joined(head, code, "main :: IO ()", "main = pure ()")
                else -> joined(head, "main = print $", code.prependIndent("    "))
            }
            "php" -> joined(if (code.trimStart().startsWith("<?")) "" else "<?php", head, code)
            else -> joined(head, code)
        }
    }

    private val cFunction = Regex("""^[A-Za-z_][\w\s*&<>:,]*\b[A-Za-z_]\w*\s*\([^;{]*\)\s*\{""")

    private val importLines = mapOf(
        "js" to Regex("""^(import\s.*|(const|let|var)\s+.*=\s*require\(.*\).*)$"""),
        "ts" to Regex("""^(import\s.*|(const|let|var)\s+.*=\s*require\(.*\).*)$"""),
        "py" to Regex("""^(import|from)\s.*$"""),
        "rb" to Regex("""^require(_relative)?\b.*$"""),
        "lua" to Regex("""^local\s+\w+\s*=\s*require\b.*$"""),
        "pl" to Regex("""^use\s.*$"""),
        "php" to Regex("""^(use\s.*|(require|include)(_once)?\b.*)$"""),
        "c" to Regex("""^#\s*(include|define)\b.*$"""),
        "cpp" to Regex("""^(#\s*(include|define)\b.*|using\s+namespace\s.*)$"""),
        "rs" to Regex("""^use\s.*$"""),
        "java" to Regex("""^import\s.*$"""),
        "kt" to Regex("""^import\s.*$"""),
        "dart" to Regex("""^import\s.*$"""),
        "swift" to Regex("""^import\s.*$"""),
        "zig" to Regex("""^const\s+\w+\s*=\s*@import\(.*$"""),
        "nim" to Regex("""^(import|from)\s.*$"""),
        "cr" to Regex("""^require\s.*$"""),
        "hs" to Regex("""^(import\s.*|\{-#\s*LANGUAGE.*)$"""),
        "exs" to Regex("""^(import|alias|require|use)\s.*$"""),
    )

    /** Import lines at the left edge; one that opens a bracket runs on until it is closed. */
    private fun importsOf(text: String, ext: String): List<String> {
        val pattern = importLines[ext] ?: return emptyList()
        val lines = text.lines()
        val found = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val first = lines[i]
            // `import {` alone does not match a pattern that wants the rest, so look at the start only.
            if (pattern.matches(first) || (ext in setOf("js", "ts") && first.startsWith("import "))) {
                var whole = first
                while (whole.count { it in "({" } > whole.count { it in ")}" } && i + 1 < lines.size) whole += "\n" + lines[++i]
                found += whole
            }
            i++
        }
        return found.distinct()
    }

    private fun goImports(text: String): List<String> {
        val single = Regex("""(?m)^import\s+((\w+\s+)?"[^"]+")""").findAll(text).map { it.groupValues[1] }
        val grouped = Regex("""(?ms)^import\s*\((.*?)\)""").findAll(text).flatMap { it.groupValues[1].lines() }
            .map { it.substringBefore("//").trim() }.filter { it.endsWith("\"") }
        return (single + grouped).distinct().toList()
    }

    /** The name Go code uses for an import: its alias, or the last part of the path that isn't a version. */
    private fun goName(spec: String): String {
        val alias = spec.substringBefore('"').trim()
        if (alias.isNotEmpty()) return alias
        val parts = spec.trim('"').split('/')
        val last = if (parts.size > 1 && Regex("v\\d+").matches(parts.last())) parts[parts.size - 2] else parts.last()
        return last.removePrefix("go-").substringBefore('.')
    }

    private fun dedent(code: String): String {
        // A selection often starts in the middle of the first line's indent.
        val lines = code.trim('\n').lines()
        val others = lines.drop(1).filter { it.isNotBlank() }
        val shared = (others.ifEmpty { lines }).minOfOrNull { line -> line.takeWhile { it == ' ' || it == '\t' }.length } ?: 0
        val own = lines.first().takeWhile { it == ' ' || it == '\t' }.length
        // `if x:` picked without its indent: what follows must stay deeper than it.
        val cut = if (own == 0 && others.isNotEmpty() && lines.first().trimEnd().let { it.endsWith(":") || it.endsWith("{") }) {
            others.lastOrNull { it.trimStart().startsWith("}") }?.let { l -> l.takeWhile { it == ' ' || it == '\t' }.length } ?: 0
        } else shared
        return (listOf(lines.first().drop(minOf(own, cut))) + lines.drop(1).map { it.drop(minOf(cut, it.takeWhile { c -> c == ' ' || c == '\t' }.length)) }).joinToString("\n")
    }

    private inline fun eachLine(text: String, action: (number: Int, start: Int, line: String) -> Unit) {
        var start = 0
        var number = 0
        while (true) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            action(number++, start, text.substring(start, end))
            if (end == text.length) return
            start = end + 1
        }
    }
}
