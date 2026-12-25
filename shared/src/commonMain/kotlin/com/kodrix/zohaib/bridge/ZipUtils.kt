package com.kodrix.zohaib.bridge

import com.kodrix.zohaib.files.ProjectFiles
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object ZipUtils {
    /** Zips a project under its own folder name. node_modules is left out: npm install brings it back. */
    fun zipDirectory(sourceDir: File, output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            fun add(file: File, name: String) {
                when {
                    Files.isSymbolicLink(file.toPath()) -> Unit
                    file.isDirectory -> {
                        if (file.name == "node_modules") return
                        zip.putNextEntry(ZipEntry("$name/"))
                        zip.closeEntry()
                        file.listFiles().orEmpty().forEach { add(it, "$name/${it.name}") }
                    }
                    else -> {
                        zip.putNextEntry(ZipEntry(name))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            add(sourceDir, sourceDir.name)
        }
    }

    /**
     * Unpacks a project into [projectsRoot] and returns its folder name. A zip with one folder
     * inside keeps that folder's name, anything else is named [fallbackName]. A name that is taken
     * gets a number, and a zip that turns out to be broken leaves nothing behind.
     */
    fun importProject(zipFile: File, projectsRoot: File, fallbackName: String): String {
        val staging = Files.createTempDirectory(projectsRoot.toPath(), ".import").toFile()
        try {
            unzip(zipFile, staging)
            val content = staging.listFiles().orEmpty().filter { it.name != "__MACOSX" && it.name != ".DS_Store" }
            if (content.isEmpty()) throw IOException("it is not a zip file, or it is empty")
            val single = content.singleOrNull()?.takeIf { it.isDirectory }
            val wanted = (single?.name ?: fallbackName).trim().replace(' ', '-').takeIf { ProjectFiles.problemWithName(it) == null } ?: "project"
            var name = wanted
            var number = 2
            while (File(projectsRoot, name).exists()) name = "$wanted-${number++}"
            Files.move((single ?: staging).toPath(), File(projectsRoot, name).toPath())
            return name
        } finally {
            if (staging.exists()) ProjectFiles.delete(staging)
        }
    }

    fun unzip(zipFile: File, targetDir: File) {
        val root = targetDir.canonicalFile.toPath()
        ZipInputStream(FileInputStream(zipFile).buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val target = root.resolve(entry.name.replace('\\', '/')).normalize()
                // Never write outside the target, whatever the names in the zip say.
                if (!target.startsWith(root)) throw SecurityException("Blocked an unsafe path in the zip: ${entry.name}")
                val file = target.toFile()
                if (entry.isDirectory || entry.name.endsWith("/")) {
                    file.mkdirs()
                } else {
                    file.parentFile?.mkdirs()
                    file.outputStream().use { zis.copyTo(it) }
                }
                entry = zis.nextEntry
            }
        }
    }
}
