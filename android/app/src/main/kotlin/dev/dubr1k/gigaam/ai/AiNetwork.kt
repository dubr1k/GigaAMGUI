package dev.dubr1k.gigaam.ai

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject

internal class HttpFailure(val status: Int) : IOException()
internal class IncompleteResponse : IOException()

private fun JSONObject.price(key: String) = optDouble(key).takeIf { it.isFinite() && it >= 0 }
private fun JSONArray.includesText() = (0 until length()).any { optString(it) == "text" }
private val nonChat = Regex("embedding|whisper|moderation|dall-e|gpt-image|tts-|audio|realtime|transcri|sora-|babbage|davinci|search-preview|deep-research|rerank|image-gen", RegexOption.IGNORE_CASE)

internal fun JSONObject.model(): AiModel {
    val prices = optJSONObject("pricing")
    return AiModel(
        getString("id"), optInt("context_length").takeIf { it > 0 },
        prices?.price("prompt"), prices?.price("completion"),
        optJSONObject("top_provider")?.optInt("max_completion_tokens")?.takeIf { it > 0 },
        optString("name", getString("id")),
    )
}

internal fun AiModel.json(): JSONObject = JSONObject().put("id", id).put("name", name)
    .put("context_length", context)
    .put("pricing", JSONObject().put("prompt", input).put("completion", output))
    .put("top_provider", JSONObject().put("max_completion_tokens", maxOutput))

internal fun parseCatalog(raw: String): List<AiModel> {
    val data = JSONObject(raw).getJSONArray("data")
    return (0 until data.length()).mapNotNull { i ->
        val entry = data.optJSONObject(i) ?: return@mapNotNull null
        val id = entry.optString("id")
        val arch = entry.optJSONObject("architecture") ?: entry
        val inputs = arch.optJSONArray("input_modalities")
        val outputs = arch.optJSONArray("output_modalities")
        if (id.isBlank() || id.any { it.isISOControl() } || inputs?.includesText() == false ||
            outputs?.includesText() == false || (outputs == null && nonChat.containsMatchIn(id))
        ) null else entry.model()
    }.distinctBy { it.id }.sortedBy { it.name.lowercase() }
}

internal class AiNetwork(
    private val url: String,
    private val token: String,
    private val timeoutSeconds: Int = 180,
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    init {
        require(endpoint(url) == url && token.isNotBlank() && token.all { it.code in 33..126 })
    }

    suspend fun catalog(): List<AiModel> {
        // OpenRouter serves the catalog even if the caller is not authenticated.
        if (url == ROUTER) JSONObject(request("key", null)).getJSONObject("data")
        return parseCatalog(request("models", null)).also { require(it.isNotEmpty()) }
    }

    suspend fun complete(model: String, system: String, input: String, limit: Int): String {
        fun message(role: String, text: String) = JSONObject().put("role", role).put("content", text)
        val payload = JSONObject().put("model", model)
            .put(if (url == OPEN_AI) "max_completion_tokens" else "max_tokens", limit)
            .put("messages", JSONArray().put(message("system", system)).put(message("user", input)))
        val choice = JSONObject(request("chat/completions", payload)).getJSONArray("choices").getJSONObject(0)
        if (choice.optString("finish_reason") != "stop") throw IncompleteResponse()
        return (choice.getJSONObject("message").opt("content") as? String)
            ?.takeIf { it.isNotBlank() } ?: throw IncompleteResponse()
    }

    private suspend fun request(path: String, body: JSONObject?): String = suspendCancellableCoroutine { cont ->
        Dispatchers.IO.asExecutor().execute {
            cont.resumeWith(runCatching {
                val connection = open(URL("$url/$path"))
                cont.invokeOnCancellation { Dispatchers.IO.asExecutor().execute { connection.disconnect() } }
                try {
                    check(cont.isActive)
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = 15000
                    connection.readTimeout = if (body == null) 120_000 else Math.multiplyExact(timeoutSeconds, 1000)
                    connection.setRequestProperty("Authorization", "Bearer $token")
                    connection.setRequestProperty("Accept", "application/json")
                    if (body != null) {
                        val bytes = body.toString().toByteArray()
                        connection.requestMethod = "POST"
                        connection.doOutput = true
                        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        connection.setFixedLengthStreamingMode(bytes.size)
                        check(cont.isActive)
                        connection.outputStream.use { it.write(bytes) }
                    }
                    val status = connection.responseCode
                    if (status !in 200..299) throw HttpFailure(status)
                    connection.inputStream.use { stream ->
                        val result = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            check(cont.isActive)
                            val n = stream.read(buffer)
                            if (n < 0) break
                            if (result.size() + n > 12 * 1024 * 1024) throw IOException()
                            result.write(buffer, 0, n)
                        }
                        result.toString("UTF-8")
                    }
                } finally {
                    connection.disconnect()
                }
            })
        }
    }
}