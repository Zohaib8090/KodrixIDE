package com.kodrix.zohaib.agent

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClaudeCodeInstallTest {
    private fun tgz(vararg files: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { z ->
            files.forEach { (name, data) ->
                val h = ByteArray(512)
                name.toByteArray().copyInto(h)
                "%011o".format(data.size).toByteArray().copyInto(h, 124)
                h[156] = '0'.code.toByte()
                z.write(h); z.write(data); z.write(ByteArray((512 - data.size % 512) % 512))
            }
            z.write(ByteArray(1024))
        }
        return out.toByteArray()
    }

    private fun failure(block: suspend () -> Unit): String? = runBlocking { try { block(); null } catch (e: IOException) { e.message } }

    @Test
    fun installsOnlyWhatMatchesTheHashAndReplacesTheOldVersion() {
        val program = ByteArray(200_001) { (it * 31).toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        var version = "2.0.1"
        var good = true
        val file = tgz("package/package.json" to "{}".toByteArray(), "package/claude" to program, "package/../evil" to "x".toByteArray())
        server.createContext("/") { x ->
            val sha = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(if (good) file else ByteArray(1)))
            val body = when {
                x.requestURI.path.endsWith(".tgz") -> file
                x.requestURI.path.endsWith("/latest") -> "{\"version\":\"$version\"}".toByteArray()
                x.requestURI.path.endsWith("claude-code-linux-arm64-musl/$version") -> "{\"dist\":{\"tarball\":\"$base/a/b.tgz\",\"integrity\":\"sha512-$sha\",\"unpackedSize\":200003}}".toByteArray()
                else -> { x.sendResponseHeaders(404, -1); return@createContext }
            }
            x.sendResponseHeaders(200, body.size.toLong()); x.responseBody.use { it.write(body) }
        }
        server.start()
        val dir = Files.createTempDirectory("cc").toFile()
        val install = ClaudeCodeInstall(dir, "arm64", base)
        assertEquals(null, install.installedVersion)
        val progress = mutableListOf<Float>()
        runBlocking { install.install(install.latest()) { progress.add(it) } }
        assertEquals("2.0.1", install.installedVersion)
        assertTrue(install.program("2.0.1").readBytes().contentEquals(program) && install.program("2.0.1").canExecute())
        assertTrue(progress.last() > 0.99f)

        version = "2.0.2"; good = false
        assertTrue("doesn't match" in failure { install.install(install.latest()) }!!)
        assertEquals("2.0.1", install.installedVersion, "a bad download must leave the working version alone")
        good = true
        runBlocking { install.install(install.latest()) }
        assertEquals("2.0.2", install.installedVersion)
        assertEquals(listOf("2.0.2"), File(dir, "versions").list()!!.toList())
        assertTrue(dir.walk().none { it.name == "evil" } && !File(dir.parentFile, "evil").exists())
        assertTrue("404" in failure { ClaudeCodeInstall(dir, "x64", base).latest() }!!)
        install.remove()
        assertEquals(null, install.installedVersion)
        server.stop(0)
    }

    @Test
    fun theProxyPassesConnectionsOnOnlyWithItsPassword() {
        val echo = java.net.ServerSocket(0)
        kotlin.concurrent.thread(isDaemon = true) { echo.accept().use { s -> val b = ByteArray(4); s.getInputStream().read(b); s.getOutputStream().write(b.reversedArray()) } }
        LoopbackProxy().use { proxy ->
            val uri = URI(proxy.url)
            fun connect(auth: String?): Pair<Socket, String> {
                val s = Socket("127.0.0.1", uri.port).apply { soTimeout = 5_000 }
                s.getOutputStream().write("CONNECT localhost:${echo.localPort} HTTP/1.1\r\n${auth?.let { "Proxy-Authorization: Basic ${Base64.getEncoder().encodeToString(it.toByteArray())}\r\n" }.orEmpty()}\r\n".toByteArray())
                val b = ByteArray(200)
                val n = s.getInputStream().read(b)
                return s to String(b, 0, n)
            }
            assertTrue("407" in connect(null).second)
            assertTrue("407" in connect("kodrix:wrong").second)
            val (s, answer) = connect(uri.userInfo)
            assertTrue("200" in answer)
            s.getOutputStream().write("abcd".toByteArray())
            val b = ByteArray(4); s.getInputStream().read(b)
            assertEquals("dcba", String(b))
        }
    }
}
