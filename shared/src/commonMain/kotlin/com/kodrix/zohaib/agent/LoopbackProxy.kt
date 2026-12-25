package com.kodrix.zohaib.agent

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.concurrent.thread

/**
 * Lets a Linux program reach the internet from inside an Android app. Such a program finds the name
 * server in /etc/resolv.conf, which Android doesn't have. This proxy listens on this device only and looks
 * names up the way the app does. It passes encrypted connections on unread. Other apps on the device
 * can't use it, because each start makes a new password.
 */
class LoopbackProxy : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val password = ByteArray(18).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val expected = ("Basic " + Base64.getEncoder().encodeToString("kodrix:$password".toByteArray())).toByteArray()

    val url = "http://kodrix:$password@127.0.0.1:${server.localPort}"

    init {
        thread(name = "loopback-proxy", isDaemon = true) {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: IOException) { break }
                thread(name = "loopback-proxy-connection", isDaemon = true) { serve(client) }
            }
        }
    }

    override fun close() = server.close()

    private fun serve(client: Socket) {
        var target: Socket? = null
        try {
            client.soTimeout = 30_000
            val head = readHead(client.getInputStream()) ?: return
            val lines = head.split("\r\n")
            val (method, address) = lines[0].split(' ').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
            val given = lines.drop(1).firstOrNull { it.startsWith("proxy-authorization:", ignoreCase = true) }?.substringAfter(':')?.trim().orEmpty()
            val port = address.substringAfterLast(':').toIntOrNull()
            fun refuse(status: String) = client.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            if (!MessageDigest.isEqual(given.toByteArray(), expected)) return refuse("407 Proxy Authentication Required")
            if (method != "CONNECT" || port == null) return refuse("405 Method Not Allowed")
            val out = Socket()
            target = out
            try { out.connect(InetSocketAddress(address.substringBeforeLast(':').trim('[', ']'), port), 20_000) } catch (_: IOException) { return refuse("502 Bad Gateway") }
            client.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            client.soTimeout = 0
            val up = thread(name = "loopback-proxy-up", isDaemon = true) { copy(client, out) }
            copy(out, client)
            up.join()
        } catch (_: IOException) {
            // one side went away
        } finally {
            try { client.close() } catch (_: IOException) { }
            try { target?.close() } catch (_: IOException) { }
        }
    }

    private fun readHead(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 16_384) {
            val c = input.read()
            if (c < 0) return null
            sb.append(c.toChar())
            if (sb.endsWith("\r\n\r\n")) return sb.toString()
        }
        return null
    }

    private fun copy(from: Socket, to: Socket) {
        val buf = ByteArray(16_384)
        try {
            while (true) {
                val n = from.getInputStream().read(buf)
                if (n < 0) break
                to.getOutputStream().write(buf, 0, n)
            }
            to.shutdownOutput()
        } catch (_: IOException) {
            try { to.close() } catch (_: IOException) { }
        }
    }
}
