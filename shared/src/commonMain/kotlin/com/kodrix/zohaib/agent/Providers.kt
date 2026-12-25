package com.kodrix.zohaib.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.concurrent.thread

enum class ApiFormat(val label: String) { OPENAI("OpenAI format"), ANTHROPIC("Anthropic format") }

data class ModelInfo(val id: String, /** Tokens it can take; 0 when the provider doesn't say. */ val window: Int = 0)

/** A service the user added, with their key. */
data class ProviderSetup(
    val id: String,
    val label: String,
    val format: ApiFormat,
    val baseUrl: String,
    val key: String = "",
    val models: List<ModelInfo> = emptyList(),
)

/** Services that need only a key. Anything else can be added with its address. */
object KnownProviders {
    class Known(val id: String, val label: String, val baseUrl: String, val keyPage: String, val format: ApiFormat = ApiFormat.OPENAI, val hint: String = "")

    val all = listOf(
        Known("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "https://openrouter.ai/keys", hint = "One key for models from many companies"),
        Known("anthropic", "Anthropic", "https://api.anthropic.com/v1", "https://platform.claude.com/settings/keys", ApiFormat.ANTHROPIC, "Claude, paid per use"),
        Known("openai", "OpenAI", "https://api.openai.com/v1", "https://platform.openai.com/api-keys", hint = "GPT, paid per use"),
        Known("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "https://aistudio.google.com/apikey"),
        Known("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "https://platform.deepseek.com/api_keys"),
        Known("groq", "Groq", "https://api.groq.com/openai/v1", "https://console.groq.com/keys"),
        Known("mistral", "Mistral", "https://api.mistral.ai/v1", "https://console.mistral.ai/api-keys"),
        Known("xai", "xAI", "https://api.x.ai/v1", "https://console.x.ai"),
    )
}

/** Where the setups are kept. The app encrypts them, because they hold keys. */
interface ProviderVault {
    fun read(): String?
    fun write(text: String)
}

/** The user's services and keys, and the client that talks to them directly from this device. */
class ProviderClient(private val vault: ProviderVault) : ModelClient {
    private val _setups = MutableStateFlow(load())
    val setups = _setups.asStateFlow()

    fun infos(): List<ProviderInfo> = _setups.value.map { s -> ProviderInfo(s.id, s.label, s.format.name, s.models.map { it.id }, true, false, anyModel = true) }

    override fun window(provider: String, model: String): Int? =
        _setups.value.firstOrNull { it.id == provider }?.models?.firstOrNull { it.id == model }?.window?.takeIf { it > 0 }

    /** Checks the key by asking for the service's models, and saves the setup when that works. */
    suspend fun connect(setup: ProviderSetup): ProviderSetup {
        val address = setup.baseUrl.trim().trimEnd('/')
        checkAddress(address)?.let { throw ModelException(400, it) }
        val clean = setup.copy(baseUrl = address, key = setup.key.trim())
        val found = try {
            models(clean)
        } catch (e: ModelException) {
            // Some small servers have no list; then the models that the user typed have to do.
            if (setup.models.isEmpty() || e.status != 404 && e.status != 405) throw e
            emptyList()
        }
        val typed = setup.models.filter { t -> found.none { it.id == t.id } }
        val ready = clean.copy(models = typed + found)
        if (ready.models.isEmpty()) throw ModelException(404, "The service lists no models. Type the name of one.")
        save(_setups.value.filter { it.id != ready.id } + ready)
        return ready
    }

    fun remove(id: String) = save(_setups.value.filter { it.id != id })

    private suspend fun models(s: ProviderSetup): List<ModelInfo> {
        val answer = exchange(s, "/models" + if (s.format == ApiFormat.ANTHROPIC) "?limit=1000" else "", null) { conn -> conn.inputStream.bufferedReader().use { it.readText() } }
        val list = try { agentJson.parseToJsonElement(answer) } catch (_: Exception) { throw ModelException(0, "This address doesn't answer like an AI service") }
        val items = (list as? JsonObject)?.get("data") as? JsonArray ?: list as? JsonArray ?: throw ModelException(0, "This address doesn't answer like an AI service")
        return items.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = o["id"].textOrNull()?.removePrefix("models/") ?: return@mapNotNull null
            // The agent is no use without tools; OpenRouter says which models have them.
            val can = (o["supported_parameters"] as? JsonArray)?.map { it.textOrNull() }
            if (can != null && "tools" !in can || NOT_CHAT.containsMatchIn(id)) return@mapNotNull null
            ModelInfo(id, (o["context_length"].textOrNull() ?: o["max_input_tokens"].textOrNull() ?: o["context_window"].textOrNull())?.toDoubleOrNull()?.toInt() ?: 0)
        }
    }

    override suspend fun chat(provider: String, model: String, messages: List<ChatMessage>, tools: List<ToolDefinition>, onText: (String) -> Unit): ChatResponse {
        val s = _setups.value.firstOrNull { it.id == provider } ?: throw ModelException(401, "This AI service isn't set up any more. Pick another one.")
        if (s.format == ApiFormat.ANTHROPIC) return stream(s, "/messages", AnthropicCodec.request(model, messages, tools), AnthropicCodec.StreamReader(onText))
        val marks = model.startsWith("anthropic/")
        return try {
            stream(s, "/chat/completions", ChatCodec.request(model, messages, tools, cacheMarks = marks), ChatCodec.StreamReader(onText))
        } catch (e: ModelException) {
            if (e.status !in setOf(400, 422) || "stream_options" !in e.message.orEmpty()) throw e
            stream(s, "/chat/completions", ChatCodec.request(model, messages, tools, countTokens = false, cacheMarks = marks), ChatCodec.StreamReader(onText))
        }
    }

    private suspend fun stream(s: ProviderSetup, path: String, body: JsonObject, reader: AnswerReader): ChatResponse = exchange(s, path, body.toString()) { conn ->
        conn.inputStream.bufferedReader(Charsets.UTF_8).use { input -> while (!reader.done) reader.line(input.readLine() ?: break) }
        if (reader.isEmpty) throw ModelException(0, "The model sent an empty answer")
        if (!reader.complete) throw ModelException(0, "The answer was cut off")
        reader.result()
    }

    /** One request, on a thread of its own, so that Stop returns at once even while the read is blocked. */
    private suspend fun <T> exchange(s: ProviderSetup, path: String, body: String?, read: (HttpURLConnection) -> T): T {
        val conn = URL(s.baseUrl + path).openConnection() as HttpURLConnection
        val answer = CompletableDeferred<T>()
        thread(name = "agent-model", isDaemon = true) {
            try {
                conn.instanceFollowRedirects = false // a redirect could carry the key to another site
                conn.connectTimeout = 15_000
                conn.readTimeout = 300_000 // between two pieces: a model can think for minutes before it writes
                if (s.format == ApiFormat.ANTHROPIC) {
                    conn.setRequestProperty("x-api-key", s.key)
                    conn.setRequestProperty("anthropic-version", "2023-06-01")
                } else if (s.key.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer ${s.key}")
                if (body != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val status = conn.responseCode
                if (status !in 200..299) throw explain(s, ChatCodec.errorFrom(status, conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()), status)
                answer.complete(read(conn))
            } catch (e: IOException) {
                answer.completeExceptionally(ModelException(0, "Couldn't reach ${s.label}: ${e.message ?: e.javaClass.simpleName}"))
            } catch (e: Throwable) {
                answer.completeExceptionally(e)
            } finally {
                conn.disconnect()
            }
        }
        try {
            return answer.await()
        } catch (e: CancellationException) {
            answer.cancel()
            thread(isDaemon = true) { conn.disconnect() } // waits for a blocked read in some versions
            throw e
        }
    }

    private fun explain(s: ProviderSetup, e: ModelException, http: Int): ModelException {
        val said = e.message.orEmpty().replace(s.key.ifEmpty { "\u0000" }, "[key]")
        return ModelException(http, when (http) {
            401, 403 -> "${s.label} didn't accept the key: $said"
            402 -> "${s.label} says there is no credit left: $said"
            429 -> "${s.label} says it is too much for now: $said"
            in 300..399 -> "${s.label} wants to send the request to another address. Check the address."
            else -> said
        })
    }

    @Synchronized
    private fun save(list: List<ProviderSetup>) {
        vault.write(buildJsonArray {
            list.forEach { s ->
                add(buildJsonObject {
                    put("id", s.id); put("label", s.label); put("format", s.format.name); put("url", s.baseUrl); put("key", s.key)
                    put("models", buildJsonArray { s.models.forEach { add("${it.window} ${it.id}") } })
                })
            }
        }.toString())
        _setups.value = list
    }

    private fun load(): List<ProviderSetup> = try {
        (agentJson.parseToJsonElement(vault.read() ?: "[]") as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            ProviderSetup(
                o["id"].textOrNull() ?: return@mapNotNull null, o["label"].textOrNull().orEmpty(),
                ApiFormat.values().firstOrNull { it.name == o["format"].textOrNull() } ?: ApiFormat.OPENAI, o["url"].textOrNull().orEmpty(), o["key"].textOrNull().orEmpty(),
                o.array("models").mapNotNull { m -> m.textOrNull()?.let { ModelInfo(it.substringAfter(' '), it.substringBefore(' ').toIntOrNull() ?: 0) } },
            )
        }
    } catch (_: Exception) { emptyList() }

    companion object {
        private val NOT_CHAT = Regex("embed|whisper|tts|transcri|moderation|dall-e|imagen|image|audio|realtime|veo|sora|guard|rerank|ocr|aqa", RegexOption.IGNORE_CASE)

        /** Why this address can't be used, or null. A key may travel unencrypted only inside this device. */
        fun checkAddress(url: String): String? {
            val u = try { URI(url) } catch (_: Exception) { null }
            val host = u?.host ?: return "This isn't a full address. It looks like https://example.com/v1"
            if (u.scheme == "https") return null
            val here = host == "localhost" || host == "127.0.0.1"
            return if (u.scheme == "http" && here) null else "Use an https address. Plain http works only for a server on this device."
        }
    }
}
