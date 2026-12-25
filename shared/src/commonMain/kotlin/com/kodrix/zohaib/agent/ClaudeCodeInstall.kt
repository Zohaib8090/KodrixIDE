package com.kodrix.zohaib.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream

/**
 * Gets Claude Code from npm, where Anthropic publishes it, and keeps it exactly as published: the
 * download has to match npm's integrity hash, and nothing in the file is changed. It is started through
 * [loader], the C library's own loader, because the file asks for one in a place Android doesn't have.
 */
class ClaudeCodeInstall(
    val dir: File,
    /** "arm64" or "x64" */
    private val cpu: String,
    private val registry: String = "https://registry.npmjs.org",
) {
    class Release(val version: String, internal val tarball: String, internal val integrity: String, val bytes: Long)

    val loader = File(dir, "ld-musl.so")
    private val current = File(dir, "current")
    private val versions = File(dir, "versions")

    val installedVersion: String?
        get() = try { current.readText().trim().takeIf { program(it).isFile } } catch (_: IOException) { null }

    fun program(version: String) = File(versions, "$version/claude")

    suspend fun latest(): Release = withContext(Dispatchers.IO) {
        val version = json("$registry/@anthropic-ai/claude-code/latest")["version"].textOrNull() ?: throw IOException("npm gave no version")
        if (!Regex("[0-9A-Za-z.+-]+").matches(version)) throw IOException("npm gave a strange version")
        val dist = json("$registry/@anthropic-ai/claude-code-linux-$cpu-musl/$version")["dist"] as? JsonObject ?: throw IOException("Claude Code $version has no build for this device")
        val tarball = dist["tarball"].textOrNull().orEmpty()
        if (!tarball.startsWith("$registry/")) throw IOException("npm points to another site for the download")
        Release(version, tarball, dist["integrity"].textOrNull().orEmpty(), dist["unpackedSize"].textOrNull()?.toLongOrNull() ?: 0)
    }

    /** Downloads, checks, and only then makes [release] the one that runs. [onProgress] gets 0 to 1. */
    suspend fun install(release: Release, onProgress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
        val wanted = release.integrity.split(' ').firstOrNull { it.startsWith("sha512-") }?.removePrefix("sha512-") ?: throw IOException("npm gave no hash to check the download against")
        versions.mkdirs()
        val free = dir.usableSpace
        if (free in 1 until release.bytes + SPARE_BYTES) {
            throw IOException("Claude Code needs about ${(release.bytes + SPARE_BYTES) / 1_000_000} MB of free space, and ${free / 1_000_000} MB is left")
        }
        val part = File(versions, "part").apply { deleteRecursively(); mkdirs() }
        try {
            val sha = MessageDigest.getInstance("SHA-512")
            val context = currentCoroutineContext()
            open(release.tarball).let { c ->
                try {
                    val checked = DigestInputStream(c.inputStream.buffered(65_536), sha)
                    var written = 0L
                    val tar = GZIPInputStream(checked, 65_536)
                    unpack(tar) { name, content ->
                        val short = name.removePrefix("package/")
                        if (short !in KEPT) return@unpack
                        File(part, short).outputStream().use { out ->
                            val buf = ByteArray(65_536)
                            while (true) {
                                context.ensureActive()
                                val n = content.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                written += n
                                if (release.bytes > 0) onProgress((written.toFloat() / release.bytes).coerceAtMost(1f))
                            }
                        }
                    }
                    val rest = ByteArray(65_536)
                    while (checked.read(rest) >= 0) { /* the hash covers every byte of the download */ }
                } finally { c.disconnect() }
            }
            if (Base64.getEncoder().encodeToString(sha.digest()) != wanted) throw IOException("The download doesn't match the hash npm lists for it, so it was thrown away")
            val program = File(part, "claude")
            if (!program.isFile) throw IOException("The package holds no program")
            program.setExecutable(true, true)
            val target = File(versions, release.version)
            target.deleteRecursively()
            if (!part.renameTo(target)) throw IOException("Couldn't move the new version into place")
            File(dir, "current.new").apply { writeText(release.version) }.renameTo(current)
            versions.listFiles()?.filter { it != target }?.forEach { it.deleteRecursively() }
        } finally {
            part.deleteRecursively()
        }
    }

    /** Removes the program. The sign-in belongs to Claude Code, so sign out there first to end it. */
    fun remove() {
        current.delete()
        versions.deleteRecursively()
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000
        readTimeout = 60_000
        if (responseCode != 200) { disconnect(); throw IOException("npm answered $responseCode") }
    }

    private fun json(url: String): JsonObject {
        val c = open(url)
        try {
            return agentJson.parseToJsonElement(c.inputStream.bufferedReader().readText()) as? JsonObject ?: throw IOException("npm gave an unexpected answer")
        } finally { c.disconnect() }
    }

    companion object {
        private val KEPT = setOf("claude", "LICENSE.md", "README.md", "package.json")
        private const val SPARE_BYTES = 150_000_000L

        /** Reads a tar stream. Each entry's content is limited to that entry. */
        internal fun unpack(tar: InputStream, onFile: (name: String, content: InputStream) -> Unit) {
            val header = ByteArray(512)
            while (true) {
                if (!readFully(tar, header) || header.all { it == 0.toByte() }) return
                fun text(at: Int, length: Int) = String(header, at, length, Charsets.UTF_8).substringBefore('\u0000').trim()
                val size = text(124, 12).ifEmpty { "0" }.toLongOrNull(8) ?: throw IOException("The package is damaged")
                val content = Limited(tar, size)
                if (header[156] == '0'.code.toByte() || header[156] == 0.toByte()) onFile(text(0, 100), content)
                val buf = ByteArray(8_192)
                while (content.read(buf) >= 0) { /* skip what wasn't read */ }
                val padding = ((512 - size % 512) % 512).toInt()
                if (!readFully(tar, ByteArray(padding))) throw IOException("The package is cut off")
            }
        }

        private fun readFully(input: InputStream, into: ByteArray): Boolean {
            var at = 0
            while (at < into.size) {
                val n = input.read(into, at, into.size - at)
                if (n < 0) return false
                at += n
            }
            return true
        }
    }

    private class Limited(private val input: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw IOException("The package is cut off")
            left -= n
            return n
        }
    }
}
