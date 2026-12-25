package com.kodrix.zohaib.agent

import java.io.File

/** A tool failure whose message is written for the model: it says what to do instead. */
class ToolError(message: String) : Exception(message)

/** File access for the agent. Every path is resolved inside [root]; anything outside it is refused. */
class ProjectFiles(root: File) {
    val root: File = root.canonicalFile

    /** What each file looked like before the agent first touched it; null means that it didn't exist. */
    private val originals = LinkedHashMap<String, ByteArray?>()
    /** What the model last saw of a file, to catch edits based on an outdated copy. */
    private val seen = HashMap<String, Long>()

    fun resolve(path: String): File {
        val p = path.trim().ifEmpty { "." }
        val f = (if (File(p).isAbsolute) File(p) else File(root, p)).canonicalFile
        if (f != root && !f.path.startsWith(root.path + File.separator)) {
            throw ToolError("$path is outside the project. File tools only work inside the project folder.")
        }
        return f
    }

    fun relative(f: File): String = f.path.removePrefix(root.path).trimStart(File.separatorChar).ifEmpty { "." }

    fun read(path: String, offset: Int, limit: Int): String {
        val f = existingFile(path)
        if (isBinary(f)) throw ToolError("$path is a binary file (${f.length()} bytes), so it can't be read as text.")
        val first = maxOf(offset, 1)
        val out = StringBuilder()
        var number = 0
        var shown = 0
        var full = false
        f.useLines { lines ->
            for (line in lines) {
                number++
                if (number < first || full) continue
                if (shown >= limit || out.length > MAX_READ_CHARS) { full = true; continue }
                out.append(number).append('\t').append(if (line.length > 1_000) line.take(1_000) + " [line cut]" else line).append('\n')
                shown++
            }
        }
        seen[f.path] = f.lastModified() * 31 + f.length()
        if (number == 0) return "($path is empty)"
        if (shown == 0) throw ToolError("$path has only $number lines.")
        val last = first + shown - 1
        if (last < number) out.append("[lines $first-$last of $number. Read on with offset=${last + 1}]")
        return out.toString().trimEnd('\n')
    }

    fun write(path: String, content: String): String {
        val f = resolve(path)
        if (f.isDirectory) throw ToolError("$path is a folder.")
        val exists = f.exists()
        if (exists) requireSeen(f, path)
        save(f, content)
        val lines = if (content.isEmpty()) 0 else content.trimEnd('\n').count { it == '\n' } + 1
        return "${if (exists) "Replaced" else "Created"} ${relative(f)} ($lines lines)"
    }

    fun edit(path: String, old: String, new: String, all: Boolean): String {
        val f = existingFile(path)
        if (f.length() > MAX_EDIT_BYTES || isBinary(f)) throw ToolError("$path can't be edited as text.")
        requireSeen(f, path)
        if (old.isEmpty()) throw ToolError("old_string is empty. Use write_file to create a file.")
        if (old == new) throw ToolError("old_string and new_string are the same.")
        val current = f.readText()
        // Models write \n; keep a Windows file's own line ends.
        val crlf = "\r\n" in current && "\r\n" !in old
        val from = if (crlf) old.replace("\n", "\r\n") else old
        val to = if (crlf) new.replace("\r\n", "\n").replace("\n", "\r\n") else new
        val count = occurrences(current, from)
        if (count == 0) throw ToolError(notFound(path, current, old))
        if (count > 1 && !all) {
            throw ToolError("old_string appears $count times in $path. Add surrounding lines so that it matches one place, or set replace_all.")
        }
        val at = current.indexOf(from)
        val updated = if (all) current.replace(from, to) else current.replaceRange(at, at + from.length, to)
        save(f, updated)
        val line = current.substring(0, at).count { it == '\n' } + 1
        return "Edited ${relative(f)} (${if (all && count > 1) "$count places, first at" else "at"} line $line)"
    }

    fun delete(path: String): String {
        val f = existingFile(path)
        remember(f)
        if (!f.delete()) throw ToolError("Could not delete $path.")
        return "Deleted ${relative(f)}"
    }

    fun list(path: String, depth: Int): String {
        val dir = resolve(path)
        if (!dir.exists()) throw ToolError("There is no folder $path.")
        if (dir.isFile) return relative(dir)
        val out = mutableListOf<String>()
        fun walk(d: File, level: Int) {
            for (f in d.listFiles().orEmpty().sortedWith(compareBy({ !it.isDirectory }, { it.name }))) {
                if (out.size >= MAX_ENTRIES) return
                val skip = f.isDirectory && f.name in HEAVY_DIRS
                out.add(relative(f) + (if (f.isDirectory) "/" else "") + if (skip) " (not listed)" else "")
                if (f.isDirectory && !skip && level < depth && !isLink(f)) walk(f, level + 1)
            }
        }
        walk(dir, 1)
        if (out.isEmpty()) return "(empty folder)"
        return out.joinToString("\n") + if (out.size >= MAX_ENTRIES) "\n[stopped at $MAX_ENTRIES entries; list a subfolder]" else ""
    }

    fun find(glob: String): String {
        val rx = globRegex(glob)
        val hits = files(root).filter { rx.matches(relative(it)) || ('/' !in glob && rx.matches(it.name)) }.take(MAX_ENTRIES).map { relative(it) }.toList()
        return if (hits.isEmpty()) "(no files match $glob)" else hits.sorted().joinToString("\n")
    }

    fun search(pattern: String, glob: String?, path: String?, ignoreCase: Boolean): String {
        val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
        val rx = try { Regex(pattern, options) } catch (_: Exception) { Regex(Regex.escape(pattern), options) }
        val start = resolve(path ?: ".")
        if (!start.exists()) throw ToolError("There is no $path.")
        val globRx = glob?.let { globRegex(it) }
        val out = mutableListOf<String>()
        var more = false
        for (f in files(start)) {
            if (globRx != null && !globRx.matches(relative(f)) && !globRx.matches(f.name)) continue
            if (f.length() > MAX_SEARCH_BYTES || isBinary(f)) continue
            try {
                f.useLines { lines ->
                    for ((i, line) in lines.withIndex()) {
                        if (!rx.containsMatchIn(line)) continue
                        if (out.size >= MAX_MATCHES) { more = true; break }
                        out.add("${relative(f)}:${i + 1}: ${line.trim().take(240)}")
                    }
                }
            } catch (_: java.io.IOException) { /* unreadable: skip */ }
            if (more) break
        }
        if (out.isEmpty()) return "(no matches)"
        return out.joinToString("\n") + if (more) "\n[only the first $MAX_MATCHES matches; narrow the search]" else ""
    }

    // ---- changes the agent made ----

    data class Change(val path: String, val kind: Kind, val added: Int, val removed: Int) {
        enum class Kind { CREATED, EDITED, DELETED }
    }

    @Synchronized
    fun changes(): List<Change> = originals.mapNotNull { (path, before) ->
        val f = File(path)
        val now = if (f.isFile) f.readBytes() else null
        when {
            before == null && now == null -> null
            before != null && now != null && before.contentEquals(now) -> null
            else -> {
                val (add, del) = lineDiff(before?.toString(Charsets.UTF_8).orEmpty(), now?.toString(Charsets.UTF_8).orEmpty())
                Change(relative(f), if (before == null) Change.Kind.CREATED else if (now == null) Change.Kind.DELETED else Change.Kind.EDITED, add, del)
            }
        }
    }

    /** Puts every file the agent changed with its file tools back. Changes made by commands aren't covered. */
    @Synchronized
    fun undoAll(): Int {
        val n = changes().size
        originals.forEach { (path, before) ->
            val f = File(path)
            if (before == null) f.delete() else { f.parentFile?.mkdirs(); f.writeBytes(before) }
        }
        originals.clear()
        seen.clear()
        return n
    }

    @Synchronized
    fun keepAll() = originals.clear()

    // ---- helpers ----

    private fun existingFile(path: String): File {
        val f = resolve(path)
        if (f.isDirectory) throw ToolError("$path is a folder. Use list_files.")
        if (!f.exists()) {
            val same = files(root).filter { it.name.equals(f.name, ignoreCase = true) }.take(3).map { relative(it) }.toList()
            throw ToolError("There is no file $path." + if (same.isNotEmpty()) " Did you mean ${same.joinToString(" or ")}?" else "")
        }
        return f
    }

    private fun requireSeen(f: File, path: String) {
        val stamp = seen[f.path] ?: throw ToolError("Read $path before changing it.")
        if (stamp != f.lastModified() * 31 + f.length()) throw ToolError("$path changed since you read it. Read it again first.")
    }

    @Synchronized
    /** For another program that is about to change [f] itself, so that the change shows and can be undone. */
    fun aboutToChange(f: File) {
        val c = f.canonicalFile
        if (c.path.startsWith(root.path + File.separator)) remember(c)
    }

    private fun remember(f: File) {
        if (f.path !in originals) originals[f.path] = if (f.isFile) f.readBytes() else null
    }

    private fun save(f: File, content: String) {
        remember(f)
        f.parentFile?.mkdirs()
        f.writeText(content)
        seen[f.path] = f.lastModified() * 31 + f.length()
    }

    private fun notFound(path: String, current: String, old: String): String {
        val want = old.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val have = current.lines()
        val at = want.firstOrNull()?.let { w -> have.indexOfFirst { it.trim() == w } } ?: -1
        if (at < 0) return "old_string is not in $path. Read the file again and copy the text exactly."
        val from = maxOf(0, at - 1)
        val near = have.subList(from, minOf(have.size, at + want.size + 2)).mapIndexed { i, l -> "${from + i + 1}\t$l" }
        return "old_string is not in $path exactly as written (check spaces and indentation). The closest place is:\n${near.take(40).joinToString("\n")}"
    }

    private fun files(start: File): Sequence<File> =
        if (start.isFile) sequenceOf(start)
        else start.walkTopDown().onEnter { it == start || (it.name !in HEAVY_DIRS && !isLink(it)) }.filter { it.isFile }

    private fun isLink(f: File) = f.absoluteFile.path != f.canonicalPath

    private fun isBinary(f: File): Boolean = try {
        f.inputStream().use { s ->
            val b = ByteArray(4096)
            val n = s.read(b)
            (0 until n).any { b[it] == 0.toByte() }
        }
    } catch (_: java.io.IOException) { true }

    companion object {
        private const val MAX_READ_CHARS = 48_000
        private const val MAX_EDIT_BYTES = 4_000_000L
        private const val MAX_SEARCH_BYTES = 1_000_000L
        private const val MAX_MATCHES = 100
        private const val MAX_ENTRIES = 300
        val HEAVY_DIRS = setOf(
            ".git", "node_modules", ".gradle", "build", "dist", ".next", "target", "__pycache__", ".venv", "venv",
            ".idea", ".dart_tool", ".cache", "coverage", ".cxx",
        )

        private fun occurrences(text: String, part: String): Int {
            var n = 0
            var i = text.indexOf(part)
            while (i >= 0) { n++; i = text.indexOf(part, i + part.length) }
            return n
        }

        fun globRegex(glob: String): Regex {
            val g = glob.removePrefix("./")
            val sb = StringBuilder()
            var i = 0
            var braces = 0
            while (i < g.length) {
                val c = g[i]
                when {
                    g.startsWith("**/", i) -> { sb.append("(?:.*/)?"); i += 3; continue }
                    g.startsWith("**", i) -> { sb.append(".*"); i += 2; continue }
                    c == '*' -> sb.append("[^/]*")
                    c == '?' -> sb.append("[^/]")
                    c == '{' && '}' in g.substring(i) -> { sb.append("(?:"); braces++ }
                    c == '}' && braces > 0 -> { sb.append(")"); braces-- }
                    c == ',' && braces > 0 -> sb.append("|")
                    else -> sb.append(Regex.escape(c.toString()))
                }
                i++
            }
            return Regex(sb.toString())
        }

        /** Lines added and removed, after setting aside the same start and end. Close enough for a summary. */
        fun lineDiff(before: String, after: String): Pair<Int, Int> {
            val a = if (before.isEmpty()) emptyList() else before.trimEnd('\n').split('\n')
            val b = if (after.isEmpty()) emptyList() else after.trimEnd('\n').split('\n')
            var s = 0
            while (s < a.size && s < b.size && a[s] == b[s]) s++
            var e = 0
            while (e < a.size - s && e < b.size - s && a[a.size - 1 - e] == b[b.size - 1 - e]) e++
            val left = a.subList(s, a.size - e)
            val right = b.subList(s, b.size - e)
            val counts = HashMap<String, Int>()
            left.forEach { counts[it] = (counts[it] ?: 0) + 1 }
            var same = 0
            right.forEach { l -> val n = counts[l] ?: 0; if (n > 0) { counts[l] = n - 1; same++ } }
            return (right.size - same) to (left.size - same)
        }
    }
}
