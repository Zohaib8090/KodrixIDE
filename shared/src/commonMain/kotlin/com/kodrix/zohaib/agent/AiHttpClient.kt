package com.kodrix.zohaib.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Talks to the local agent server. [restartServer] is called when the server isn't there: it shuts
 * itself down after a quiet period, which a long build can easily outlast.
 */
class AiHttpClient(
    private val baseUrl: String = "http://127.0.0.1:3080",
    private val restartServer: suspend () -> Boolean = { false },
) : ModelClient {

    override suspend fun chat(
        provider: String,
        model: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
        onText: (String) -> Unit,
    ): ChatResponse {
        val body = ChatCodec.request(provider, model, messages, tools, stream = true).toString()
        return try {
            stream(body, onText)
        } catch (e: ConnectException) {
            if (!restartServer()) throw ModelException(0, "The agent server isn't running")
            try {
                stream(body, onText)
            } catch (again: ConnectException) {
                throw ModelException(0, "The agent server isn't running")
            }
        }
    }

    /** Reads on a thread of its own, so that Stop returns at once even while the read is blocked. */
    private suspend fun stream(body: String, onText: (String) -> Unit): ChatResponse {
        val conn = URL("$baseUrl/v1/chat/completions").openConnection() as HttpURLConnection
        val answer = CompletableDeferred<ChatResponse>()
        thread(name = "agent-model", isDaemon = true) {
            try {
                answer.complete(readStream(conn, body) { if (answer.isActive) onText(it) })
            } catch (e: Throwable) {
                answer.completeExceptionally(e)
            }
        }
        try {
            return answer.await()
        } catch (e: CancellationException) {
            answer.cancel()
            // Tells the server to drop the request. Some versions wait for the read to end first.
            thread(isDaemon = true) { conn.disconnect() }
            throw e
        }
    }

    private fun readStream(conn: HttpURLConnection, body: String, onText: (String) -> Unit): ChatResponse {
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "text/event-stream")
            conn.connectTimeout = 10_000
            conn.readTimeout = 180_000 // between two pieces, not for the whole answer
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw ChatCodec.errorFrom(conn.responseCode, err)
            }
            val reader = ChatCodec.StreamReader(onText)
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
                while (!reader.done) reader.line(input.readLine() ?: break)
            }
            if (!reader.done) throw ModelException(0, "The answer was cut off")
            if (reader.isEmpty) throw ModelException(0, "The model sent an empty answer")
            return reader.result()
        } catch (e: ConnectException) {
            throw e
        } catch (e: IOException) {
            throw ModelException(0, "Lost the connection to the agent server: ${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    suspend fun listProviders(): List<ProviderInfo> = withContext(Dispatchers.IO) {
        val conn = URL("$baseUrl/providers").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5_000
            conn.readTimeout = 10_000
            if (conn.responseCode !in 200..299) throw ModelException(conn.responseCode, "Could not list the providers")
            ChatCodec.providers(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }
}
