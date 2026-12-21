package io.github.anugrah55.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** What the model is shown. [jpeg] is a base64 screenshot, or null. */
data class Ask(val system: String, val user: String, val jpeg: String? = null, val maxTokens: Int = 450)

class Reply(val provider: String, val model: String, val text: String, val firstMs: Long, val totalMs: Long, val tokens: Int?)

/** [retryable] means another provider may still manage it. */
class ChatError(val status: Int, message: String, val retryAfter: Double? = null) : IOException(message) {
    val rateLimited get() = status == 429
    val badKey get() = status == 401 || status == 403
}

/** Talks to any provider that speaks the OpenAI chat completions format. */
class ChatClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true).build(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** Streams a reply. Cancelling the coroutine cuts the connection at once. */
    suspend fun stream(p: Provider, m: Model, ask: Ask, onHeaders: ((String) -> String?) -> Unit = {}, onText: suspend (String) -> Unit): Reply =
        withContext(Dispatchers.IO) {
            val started = clock()
            val call = http.newCall(request(p, m, ask))
            // Reading blocks a thread, so a second coroutine cuts the connection when the run stops.
            val watcher = launch { try { awaitCancellation() } finally { call.cancel() } }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw error(p, response)
                    onHeaders(response::header)
                    var first = -1L
                    var tokens: Int? = null
                    val all = StringBuilder()
                    val source = response.body.source()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.substring(5).trim()
                        if (data == "[DONE]") break
                        val o = runCatching { JSONObject(data) }.getOrNull() ?: continue
                        o.optJSONObject("error")?.let { throw ChatError(it.optInt("code", 500), it.optString("message", "the provider failed midway")) }
                        (o.optJSONObject("usage") ?: o.optJSONObject("x_groq")?.optJSONObject("usage"))?.let { tokens = it.optInt("total_tokens") }
                        val delta = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                        val piece = if (delta.isNull("content")) "" else delta.optString("content")
                        if (piece.isEmpty()) continue
                        if (first < 0) first = clock() - started
                        all.append(piece)
                        onText(piece)
                    }
                    Reply(p.name, m.id, all.toString(), first, clock() - started, tokens)
                }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                throw e as? ChatError ?: ChatError(0, "could not reach ${p.name}")
            } catch (e: CancellationException) {
                throw e
            } finally {
                watcher.cancel()
            }
        }

    /** Opens the connection ahead of time, without using up a request. */
    suspend fun warm(p: Provider): Unit = withContext(Dispatchers.IO) {
        runCatching { http.newCall(Request.Builder().url("${p.url}/models").header("Authorization", "Bearer ${p.key}").build()).execute().use { it.body.bytes() } }
    }

    private fun request(p: Provider, m: Model, ask: Ask): Request {
        val content: Any = if (ask.jpeg == null) ask.user else JSONArray()
            .put(JSONObject().put("type", "text").put("text", ask.user))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,${ask.jpeg}")))
        val body = JSONObject()
            .put("model", m.id)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", ask.system))
                .put(JSONObject().put("role", "user").put("content", content)))
            .put("stream", true)
            .put("stream_options", JSONObject().put("include_usage", true))
            .put("temperature", 0)
            // Newer name on Groq, older name everywhere else.
            .put(if (p.id == "groq") "max_completion_tokens" else "max_tokens", ask.maxTokens)
        if (m.effort.isNotEmpty()) body.put("reasoning_effort", m.effort)
        if (p.id == "openrouter") body.put("provider", JSONObject().put("data_collection", "deny"))
        return Request.Builder().url("${p.url}/chat/completions")
            .header("Authorization", "Bearer ${p.key}")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
    }

    private fun error(p: Provider, r: Response): ChatError {
        val body = runCatching { r.peekBody(4000).string() }.getOrDefault("")
        val said = runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrDefault("").take(160)
        val message = when (r.code) {
            401, 403 -> "${p.name} did not accept your key"
            402 -> "${p.name} wants payment for that model"
            404 -> "${p.name} no longer offers that model"
            413 -> "the screen was too long for ${p.name}"
            429 -> "${p.name}'s free limit is used up for now" + Regex("""(tokens|requests) per (minute|day)""").find(said)?.let { " (${it.value})" }.orEmpty()
            else -> "${p.name} failed (${r.code}) $said".trim()
        }
        return ChatError(r.code, message, r.header("retry-after")?.toDoubleOrNull())
    }
}
