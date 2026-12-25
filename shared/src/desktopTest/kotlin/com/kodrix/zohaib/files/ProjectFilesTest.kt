package com.kodrix.zohaib.files

import com.kodrix.zohaib.bridge.ZipUtils
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class ProjectFilesTest {
    private val root = Files.createTempDirectory("kodrix").toFile()
    @AfterTest fun cleanUp() { root.deleteRecursively() }

    private fun file(path: String, text: String = "") = File(root, path).apply { parentFile.mkdirs(); writeText(text) }

    @Test fun neverOverwrites() {
        val notes = file("notes.txt", "keep")
        assertFailsWith<IOException> { ProjectFiles.createFile(root, "notes.txt") }
        assertFailsWith<IOException> { ProjectFiles.rename(file("other.txt", "x"), "notes.txt") }
        assertFailsWith<IOException> { ProjectFiles.moveInto(file("sub/notes.txt", "x"), root) }
        assertEquals("keep", notes.readText())
    }

    @Test fun refusesNamesThatLeaveTheFolder() {
        for (name in listOf("", " ", "..", ".", "a/b", "../x")) assertNotNull(ProjectFiles.problemWithName(name), name)
        assertNull(ProjectFiles.problemWithName(".env"))
    }

    @Test fun copiesGetAFreeName() {
        val notes = file("notes.txt", "1")
        assertEquals("notes copy.txt", ProjectFiles.copyInto(notes, root).name)
        assertEquals("notes copy 2.txt", ProjectFiles.copyInto(notes, root).name)
        assertEquals(".env copy", ProjectFiles.copyInto(file(".env"), root).name)
    }

    @Test fun aFolderCannotGoIntoItself() {
        file("a/b/c.txt")
        assertFailsWith<IOException> { ProjectFiles.moveInto(File(root, "a"), File(root, "a/b")) }
        assertFailsWith<IOException> { ProjectFiles.copyInto(File(root, "a"), File(root, "a/b")) }
    }

    @Test fun deletingALinkKeepsWhatItPointsTo() {
        val kept = file("outside/keep.txt", "x")
        File(root, "project").mkdirs()
        Files.createSymbolicLink(File(root, "project/link").toPath(), kept.parentFile.toPath())
        ProjectFiles.delete(File(root, "project"))
        assertTrue(kept.exists())
        assertFalse(File(root, "project").exists())
    }

    @Test fun findsLinesAndSkipsNoise() {
        file("src/a.js", "one\n  Needle here\n")
        file("node_modules/x/a.js", "needle")
        File(root, "b.bin").writeBytes(byteArrayOf(0) + "needle".toByteArray())
        val found = ProjectFiles.search(root, "needle")
        assertEquals(1, found.size)
        assertEquals(2 to "Needle here", found[0].line to found[0].text)
        assertEquals(emptyList(), ProjectFiles.search(root, " "))
    }

    @Test fun showsFoldersFirstAndDotfiles() {
        file("b.txt"); file(".env"); file("src/a"); file(".git/config"); file("node_modules/a")
        assertEquals(listOf("src", ".env", "b.txt"), ProjectFiles.children(root).map { it.name })
    }

    @Test fun quotesForTheShell() {
        val name = "it's \$HOME `x` \"q\".txt"
        val shown = ProcessBuilder("sh", "-c", "printf %s ${ProjectFiles.shellQuote(name)}").start().inputStream.bufferedReader().readText()
        assertEquals(name, shown)
    }

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip -> for ((name, text) in entries) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() } }
        return bytes.toByteArray()
    }

    @Test fun aProjectSurvivesExportAndImport() {
        file("demo/src/a.js", "hello"); file("demo/.env", "K=1"); file("demo/node_modules/x.js", "no")
        val zip = ByteArrayOutputStream().also { ZipUtils.zipDirectory(File(root, "demo"), it) }.toByteArray()
        val name = ZipUtils.importProject(zip.inputStream(), root, "fallback")
        assertNotEquals("demo", name, "the project that is there must stay")
        assertEquals("hello", File(root, "$name/src/a.js").readText())
        assertTrue(File(root, "$name/.env").exists())
        assertFalse(File(root, "$name/node_modules").exists())
    }

    @Test fun aZipCannotWriteOutsideItsFolder() {
        val projects = File(root, "projects").apply { mkdirs() }
        assertFails { ZipUtils.importProject(zipOf("p/ok.txt" to "1", "../../evil.txt" to "x").inputStream(), projects, "p") }
        assertFalse(File(root, "evil.txt").exists())
        assertEquals(emptyList(), projects.list().orEmpty().filterNot { it.startsWith(".") })
    }
}
