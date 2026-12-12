package com.pocketagent.app.llm

import com.pocketagent.app.data.AppJson
import kotlinx.serialization.json.*
import okhttp3.Request

/**
 * Estimated list prices (USD per 1M tokens, input / output) used for the per-chat and per-provider cost view.
 * Matching is by longest model-name prefix (after stripping a vendor prefix like "openai/"). Prices change;
 * the UI labels every figure as an estimate. Unknown / local models cost 0.
 */
object Pricing {
    data class Price(val inPerM: Double, val outPerM: Double)

    private val table: List<Pair<String, Price>> = listOf(
        "deepseek-chat" to Price(0.28, 0.42), "deepseek-reasoner" to Price(0.28, 0.42), "deepseek-coder" to Price(0.28, 0.42),
        "gpt-4o-mini" to Price(0.15, 0.60), "gpt-4o" to Price(2.50, 10.0), "gpt-4.1-nano" to Price(0.10, 0.40), "gpt-4.1-mini" to Price(0.40, 1.60), "gpt-4.1" to Price(2.0, 8.0),
        "gpt-5-nano" to Price(0.05, 0.40), "gpt-5-mini" to Price(0.25, 2.0), "gpt-5" to Price(1.25, 10.0), "o4-mini" to Price(1.10, 4.40), "o3-mini" to Price(1.10, 4.40), "o3" to Price(2.0, 8.0),
        "claude-opus-4" to Price(15.0, 75.0), "claude-sonnet-4" to Price(3.0, 15.0), "claude-3-7-sonnet" to Price(3.0, 15.0), "claude-3-5-sonnet" to Price(3.0, 15.0),
        "claude-haiku-4" to Price(1.0, 5.0), "claude-3-5-haiku" to Price(0.80, 4.0),
        "gemini-2.5-pro" to Price(1.25, 10.0), "gemini-2.5-flash-lite" to Price(0.10, 0.40), "gemini-2.5-flash" to Price(0.30, 2.50), "gemini-2.0-flash" to Price(0.10, 0.40),
        "llama-3.3-70b" to Price(0.59, 0.79), "llama-3.1-8b" to Price(0.05, 0.08), "qwen" to Price(0.29, 0.59), "mixtral" to Price(0.24, 0.24),
        "codestral" to Price(0.30, 0.90), "mistral-large" to Price(2.0, 6.0), "mistral-small" to Price(0.10, 0.30),
    ).sortedByDescending { it.first.length }

    fun priceFor(model: String?): Price? {
        val m = model?.lowercase()?.substringAfterLast('/')?.trim() ?: return null
        if (m.isEmpty()) return null
        return table.firstOrNull { m.startsWith(it.first) }?.second
    }

    /** Cost in USD for the given token counts. */
    fun cost(model: String?, inputTokens: Long, outputTokens: Long): Double {
        val p = priceFor(model) ?: return 0.0
        return inputTokens / 1_000_000.0 * p.inPerM + outputTokens / 1_000_000.0 * p.outPerM
    }

    /** Micro-dollars (stored as Long). */
    fun costMicros(model: String?, inputTokens: Long, outputTokens: Long): Long = Math.round(cost(model, inputTokens, outputTokens) * 1_000_000)

    fun format(usd: Double): String = when {
        usd == 0.0 -> "$0"
        usd < 0.01 -> "<$0.01"
        usd < 10 -> String.format(java.util.Locale.US, "$%.2f", usd)
        else -> String.format(java.util.Locale.US, "$%.1f", usd)
    }

    data class Balance(val currency: String, val amount: Double, val available: Boolean)

    /** DeepSeek GET /user/balance → {"is_available":true,"balance_infos":[{"currency":"USD","total_balance":"1.23",…}]} */
    fun parseDeepSeekBalance(body: String): Balance? {
        val o = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val avail = (o["is_available"] as? JsonPrimitive)?.booleanOrNull ?: true
        val infos = o["balance_infos"] as? JsonArray ?: return null
        val pick = infos.mapNotNull { it as? JsonObject }.let { l -> l.firstOrNull { (it["currency"] as? JsonPrimitive)?.contentOrNull == "USD" } ?: l.firstOrNull() } ?: return null
        val amt = (pick["total_balance"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return null
        return Balance((pick["currency"] as? JsonPrimitive)?.contentOrNull ?: "USD", amt, avail)
    }

    /** OpenRouter GET /api/v1/credits → {"data":{"total_credits":10,"total_usage":2.5}} */
    fun parseOpenRouterCredits(body: String): Balance? {
        val d = runCatching { AppJson.parseToJsonElement(body).jsonObject["data"]?.jsonObject }.getOrNull() ?: return null
        val total = (d["total_credits"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val used = (d["total_usage"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        return Balance("USD", total - used, total - used > 0)
    }

    /** Errors that mean "out of money / quota" → trigger the fallback model. */
    fun isQuotaError(message: String?): Boolean {
        val m = message?.lowercase() ?: return false
        return m.startsWith("http 402") || "insufficient balance" in m || "insufficient_quota" in m || "exceeded your current quota" in m ||
            "credit balance is too low" in m || "payment required" in m || ("http 429" in m && "quota" in m)
    }

    /** Fetches the account balance where the provider has an API for it (DeepSeek, OpenRouter). */
    suspend fun fetchBalance(p: ProviderConfig): Balance? = when {
        p.type == ProviderType.DEEPSEEK || p.baseUrl.contains("api.deepseek.com") -> {
            val root = p.baseUrl.trimEnd('/').removeSuffix("/v1").removeSuffix("/beta")
            Http.execute(Request.Builder().url("$root/user/balance").header("Authorization", "Bearer ${p.apiKey}").get().build()) { r ->
                if (!r.isSuccessful) throw Http.httpError(r); parseDeepSeekBalance(r.body?.string() ?: "")
            }
        }
        p.type == ProviderType.OPENROUTER -> {
            Http.execute(Request.Builder().url(p.baseUrl.trimEnd('/') + "/credits").header("Authorization", "Bearer ${p.apiKey}").get().build()) { r ->
                if (!r.isSuccessful) throw Http.httpError(r); parseOpenRouterCredits(r.body?.string() ?: "")
            }
        }
        else -> null
    }
}
