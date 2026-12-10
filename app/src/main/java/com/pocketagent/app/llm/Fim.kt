package com.pocketagent.app.llm

import com.pocketagent.app.data.AppJson
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Fill-in-the-middle completion endpoints (fast & cheap autocomplete):
 *  - DeepSeek:  POST https://api.deepseek.com/beta/completions   {model, prompt, suffix, max_tokens}  → choices[0].text
 *  - Codestral: POST https://codestral.mistral.ai/v1/fim/completions {model, prompt, suffix, max_tokens} → choices[0].message.content
 * Other providers fall back to a chat completion prompt (see EditorScreen).
 */
object Fim {
    enum class Kind { DEEPSEEK, CODESTRAL }

    data class Prepared(val url: String, val body: JsonObject)

    /** FIM support for a provider, or null. */
    fun kindFor(p: ProviderConfig): Kind? = when {
        p.type == ProviderType.DEEPSEEK -> Kind.DEEPSEEK
        p.baseUrl.contains("api.deepseek.com") -> Kind.DEEPSEEK
        p.baseUrl.contains("mistral.ai") -> Kind.CODESTRAL
        else -> null
    }

    fun defaultModel(kind: Kind) = when (kind) { Kind.DEEPSEEK -> "deepseek-chat"; Kind.CODESTRAL -> "codestral-latest" }

    /** Strips a trailing /v1 or /beta so we can build the FIM path. */
    private fun root(baseUrl: String): String = baseUrl.trimEnd('/').removeSuffix("/beta").removeSuffix("/v1")

    fun build(kind: Kind, baseUrl: String, model: String, prefix: String, suffix: String, maxTokens: Int = 128, stop: List<String> = emptyList()): Prepared {
        val url = when (kind) {
            Kind.DEEPSEEK -> root(baseUrl.ifBlank { "https://api.deepseek.com" }) + "/beta/completions"
            Kind.CODESTRAL -> root(baseUrl.ifBlank { "https://codestral.mistral.ai" }) + "/v1/fim/completions"
        }
        val body = buildJsonObject {
            put("model", model.ifBlank { defaultModel(kind) })
            put("prompt", prefix)
            put("suffix", suffix)
            put("max_tokens", maxTokens)
            put("temperature", 0.0)
            put("stream", false)
            if (stop.isNotEmpty()) putJsonArray("stop") { stop.forEach { add(it) } }
        }
        return Prepared(url, body)
    }

    /** Extracts the completion text and token usage from a FIM response. */
    fun parse(body: String): Triple<String, Long, Long> {
        val o = AppJson.parseToJsonElement(body).jsonObject
        (o["error"])?.let { throw LlmException(it.toString().take(500)) }
        val ch = (o["choices"] as? JsonArray)?.firstOrNull()?.jsonObject
        val text = (ch?.get("text") as? JsonPrimitive)?.contentOrNull
            ?: ((ch?.get("message") as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull ?: ""
        val u = o["usage"] as? JsonObject
        return Triple(text, u?.get("prompt_tokens")?.jsonPrimitive?.longOrNull ?: 0, u?.get("completion_tokens")?.jsonPrimitive?.longOrNull ?: 0)
    }

    /** Trims a completion: no more than [maxLines] lines and nothing the suffix already starts with. */
    fun clean(text: String, suffix: String, maxLines: Int = 8): String {
        var t = text.trimEnd().lines().take(maxLines).joinToString("\n")
        val sfx = suffix.trimStart()
        if (sfx.isNotEmpty() && t.trim().isNotEmpty() && sfx.startsWith(t.trim())) return ""
        // remove a duplicated tail that the suffix begins with (e.g. a closing paren)
        for (k in minOf(t.length, 40) downTo 1) { if (sfx.startsWith(t.takeLast(k)) && t.length > k) { t = t.dropLast(k); break } }
        return t
    }

    suspend fun complete(p: ProviderConfig, model: String?, prefix: String, suffix: String, maxTokens: Int = 128): Triple<String, Long, Long> {
        val kind = kindFor(p) ?: throw LlmException("Provider has no FIM endpoint")
        val prep = build(kind, p.baseUrl, model?.ifBlank { null } ?: defaultModel(kind), prefix, suffix, maxTokens)
        val req = Request.Builder().url(prep.url).header("Authorization", "Bearer ${p.apiKey}")
            .post(AppJson.encodeToString(JsonObject.serializer(), prep.body).toRequestBody("application/json".toMediaType())).build()
        return Http.execute(req) { r ->
            if (!r.isSuccessful) throw Http.httpError(r)
            parse(r.body?.string() ?: "{}")
        }
    }
}
