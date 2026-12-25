package com.kodrix.zohaib.files

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** File work for the explorer and search. Nothing here overwrites a file that already exists. */
object ProjectFiles {
    private val SKIPPED = setOf("node_modules", ".git")

    /** Why [name] can't be a file or folder name, or null when it can. */
    fun problemWithName(name: String): String? = when {
        name.isBlank() -> "The name is empty"
        name == "." || name == ".." -> "\"$name\" can't be used as a name"
        name.any { it == '/' || it == '\u0000' || it == '\n' } -> "A name can't contain /"
        name.toByteArray().size > 255 -> "The name is too long"
        else -> null
    }

    private fun childOf(parent: File, name: String): File {
        problemWithName(name)?.let { throw IOException(it) }
        val child = File(parent, name)
        if (Files.exists(child.toPath()) || Files.isSymbolicLink(child.toPath())) throw IOException("$name already exists")
        return child
    }

    fun createFile(parent: File, name: String): File = childOf(parent, name).also { it.createNewFile() }

    fun createFolder(parent: File, name: String): File = childOf(parent, name).also {
        if (!it.mkdirs()) throw IOException("$name could not be created")
    }

    fun rename(file: File, newName: String): File {
        if (newName == file.name) return file
        val parent = file.parentFile ?: throw IOException("${file.name} can't be renamed")
        return childOf(parent, newName).also { Files.move(file.toPath(), it.toPath()) }
    }

    /** A free name next to what is there already: `notes.txt`, `notes copy.txt`, `notes copy 2.txt`. */
    fun freeName(folder: File, name: String): String {
        if (!File(folder, name).exists()) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val extension = name.substring(dot)
        var candidate = "$base copy$extension"
        var number = 2
        while (File(folder, candidate).exists()) candidate = "$base copy ${number++}$extension"
        return candidate
    }

    /** Copies [source] into [folder], under a new name when its own is taken. */
    fun copyInto(source: File, folder: File): File {
        if (!source.exists()) throw IOException("${source.name} is no longer there")
        if (source.isDirectory && isInside(folder, source)) throw IOException("A folder can't be copied into itself")
        val target = File(folder, freeName(folder, source.name))
        copyTree(source, target)
        return target
    }

    fun moveInto(source: File, folder: File): File {
        if (!source.exists()) throw IOException("${source.name} is no longer there")
        if (source.parentFile?.canonicalFile == folder.canonicalFile) return source
        if (source.isDirectory && isInside(folder, source)) throw IOException("A folder can't be moved into itself")
        return childOf(folder, source.name).also { Files.move(source.toPath(), it.toPath()) }
    }

    private fun isInside(folder: File, parent: File): Boolean =
        folder.canonicalFile.toPath().startsWith(parent.canonicalFile.toPath())

    /** Links are copied as links: following them could copy far more than was asked for. */
    private fun copyTree(source: File, target: File) {
        if (source.isDirectory && !Files.isSymbolicLink(source.toPath())) {
            target.mkdirs()
            source.listFiles().orEmpty().forEach { copyTree(it, File(target, it.name)) }
        } else {
            Files.copy(source.toPath(), target.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES)
        }
    }

    /** Deletes a file or folder. Links are removed, never what they point to. */
    fun delete(file: File) {
        if (file.isDirectory && !Files.isSymbolicLink(file.toPath())) file.listFiles().orEmpty().forEach { delete(it) }
        Files.deleteIfExists(file.toPath())
    }

    /** What the explorer shows in [folder]: folders first, without the noise. */
    fun children(folder: File): List<File> = folder.listFiles().orEmpty()
        .filter { it.name !in SKIPPED && it.name != ".DS_Store" }
        .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))

    data class Match(val file: File, val line: Int, val text: String)

    /**
     * Lines containing [query], ignoring case. Skips big and binary files, and stops after
     * [limit] matches or when [isCancelled] says so.
     */
    fun search(root: File, query: String, limit: Int = 200, isCancelled: () -> Boolean = { false }): List<Match> {
        val matches = ArrayList<Match>()
        if (query.isBlank()) return matches
        val folders = ArrayDeque(listOf(root))
        while (folders.isNotEmpty()) {
            val folder = folders.removeFirst()
            for (file in folder.listFiles().orEmpty().sortedBy { it.name }) {
                if (isCancelled()) return matches
                if (Files.isSymbolicLink(file.toPath())) continue
                if (file.isDirectory) {
                    if (file.name !in SKIPPED) folders.add(file)
                    continue
                }
                if (file.length() > MAX_SEARCHED_BYTES || looksBinary(file)) continue
                try {
                    file.useLines { lines ->
                        lines.forEachIndexed { index, line ->
                            if (matches.size < limit && line.contains(query, ignoreCase = true)) {
                                matches += Match(file, index + 1, line.trim().take(200))
                            }
                        }
                    }
                } catch (_: IOException) {
                    // Unreadable files are simply not searched.
                }
                if (matches.size >= limit) return matches
            }
        }
        return matches
    }

    fun looksBinary(file: File): Boolean = try {
        file.inputStream().use { input ->
            val head = ByteArray(4096)
            val read = input.read(head)
            (0 until read.coerceAtLeast(0)).any { head[it] == 0.toByte() }
        }
    } catch (_: IOException) {
        true
    }

    /** [path] as one safe word for the shell, whatever characters it holds. */
    fun shellQuote(path: String): String = "'" + path.replace("'", "'\\''") + "'"

    private const val MAX_SEARCHED_BYTES = 1024L * 1024
}
