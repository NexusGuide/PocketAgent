package com.pocketagent.app.llm

import kotlinx.serialization.json.*

/**
 * v1.3: how hard the model thinks before it answers (the "Effort" section of the model picker, like claude.ai).
 * Stored per chat as [key] (chats.effort); new chats take the last-used value; default [MEDIUM].
 */
enum class Effort(val key: String) {
    LOW("low"), MEDIUM("medium"), HIGH("high"), EXTRA("extra"), MAX("max");

    companion object {
        val DEFAULT = MEDIUM
        fun of(key: String?): Effort = values().firstOrNull { it.key == key } ?: DEFAULT

        /**
         * Agent step budget for a run at [e]: Extra +25 %, Max +50 % (main loop capped at 300); sub-agents keep their
         * 30-step cap, raised to 40 (Extra) / 50 (Max). Low…High leave the setting as it is.
         */
        fun stepBudget(base: Int, e: Effort, isSub: Boolean): Int {
            val b = base.coerceIn(1, 200)
            val scaled = when (e) { EXTRA -> b + b / 4; MAX -> b + b / 2; else -> b }.coerceAtMost(300)
            return if (!isSub) scaled else minOf(scaled, when (e) { EXTRA -> 40; MAX -> 50; else -> 30 })
        }
    }
}

/** What one request sends for its effort (everything null = nothing extra is sent). */
data class EffortPlan(
    val reasoningEffort: String? = null,   // OpenAI-compatible top-level `reasoning_effort` (OpenAI, Groq, Gemini 3, custom)
    val openRouterEffort: String? = null,  // OpenRouter `reasoning: {effort}`
    val geminiBudget: Int? = null,         // Gemini 2.5 `extra_body.google.thinking_config.thinking_budget`
    val anthropicBudget: Int? = null,      // Anthropic `thinking: {type: enabled, budget_tokens}`
    val modelOverride: String? = null,     // DeepSeek: chat ↔ reasoner model
) {
    /** True when the request carries an effort parameter the API could reject. */
    val sendsParam: Boolean get() = reasoningEffort != null || openRouterEffort != null || geminiBudget != null || anthropicBudget != null
    companion object { val NONE = EffortPlan() }
}

/**
 * Models whose API rejected the effort parameter (HTTP 400 naming it). Requests for them send nothing from then on,
 * and the picker greys the options out. Persisted through [persist] (SettingsStore).
 */
object EffortMemory {
    private val unsupported = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val noXhigh = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    @Volatile var persist: ((Set<String>) -> Unit)? = null

    fun key(p: ProviderConfig, model: String) = p.id + "|" + model.trim().lowercase()
    fun load(keys: Set<String>) {
        unsupported.clear(); noXhigh.clear()
        keys.forEach { if (it.startsWith("x:")) noXhigh.add(it.removePrefix("x:")) else unsupported.add(it) }
    }
    fun isUnsupported(p: ProviderConfig, model: String) = key(p, model) in unsupported
    fun xhighRejected(p: ProviderConfig, model: String) = key(p, model) in noXhigh
    fun markUnsupported(p: ProviderConfig, model: String) { unsupported.add(key(p, model)); save() }
    fun markNoXhigh(p: ProviderConfig, model: String) { noXhigh.add(key(p, model)); save() }
    fun clear() { unsupported.clear(); noXhigh.clear(); save() }
    private fun save() { persist?.invoke(synchronized(unsupported) { unsupported.toSet() } + synchronized(noXhigh) { noXhigh.map { "x:$it" }.toSet() }) }
}

/** Per-provider mapping of [Effort] to request parameters. Pure (unit-tested in EffortTest). */
object EffortMap {
    private fun m(model: String) = model.trim().lowercase().substringAfterLast('/')

    /** OpenAI-style reasoning models (o-series, GPT-5, gpt-oss, codex). */
    fun isOpenAiReasoning(model: String): Boolean = Regex("^(o[1-9](-|$)|o[1-9]\\b|gpt-5|gpt-oss|codex)").containsMatchIn(m(model))

    /** Model ids that suggest `reasoning_effort: "xhigh"` support (GPT-5.2+ and the *-codex-max line). */
    fun supportsXhigh(model: String): Boolean {
        val id = m(model)
        if ("codex-max" in id) return true
        val v = Regex("^gpt-(\\d+)(?:\\.(\\d+))?").find(id) ?: return false
        val major = v.groupValues[1].toInt(); val minor = v.groupValues[2].toIntOrNull() ?: 0
        return major > 5 || (major == 5 && minor >= 2)
    }

    /** Claude models with extended thinking (3.7 Sonnet, every Claude 4.x). */
    fun isClaudeThinking(model: String): Boolean {
        val id = m(model)
        if (!id.startsWith("claude")) return false
        return "3-7" in id || "3.7" in id || Regex("claude-(sonnet|opus|haiku)-[4-9]").containsMatchIn(id) || Regex("claude-[4-9]").containsMatchIn(id)
    }

    /** Max output tokens Anthropic allows for [model] (Opus 4 / 4.1: 32k, the rest 64k). */
    fun claudeOutputCap(model: String): Int {
        val id = m(model)
        return if (Regex("opus-4(-[01])?(-|$)").containsMatchIn(id) && !Regex("opus-4-[5-9]").containsMatchIn(id)) 32_000 else 64_000
    }

    fun isGemini25(model: String) = m(model).let { it.startsWith("gemini-2.5") || it.startsWith("gemini-flash-latest") || it.startsWith("gemini-pro-latest") }
    fun isGemini3(model: String) = Regex("^gemini-[3-9]").containsMatchIn(m(model))

    /** DeepSeek models of [p] used for Low/Medium (chat) and High+ (reasoner); null when the pair is not configured. */
    fun deepSeekPair(p: ProviderConfig): Pair<String, String>? {
        val all = (p.models + p.model).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val reasoner = all.firstOrNull { "reasoner" in it.lowercase() || it.lowercase().endsWith("-r1") || "thinking" in it.lowercase() } ?: return null
        val chat = all.firstOrNull { it != reasoner && ("chat" in it.lowercase() || it.lowercase().startsWith("deepseek-v")) } ?: return null
        return chat to reasoner
    }

    /** OpenRouter model ids that take `reasoning`. */
    fun isOpenRouterReasoning(model: String): Boolean {
        val id = model.trim().lowercase()
        if (id.endsWith(":thinking")) return true
        val tail = m(id)
        return isOpenAiReasoning(tail) || isClaudeThinking(tail) || isGemini25(tail) || isGemini3(tail) ||
            Regex("(deepseek-r1|deepseek-reasoner|deepseek-v3\\.[1-9]|grok-3-mini|grok-[4-9]|qwq|qwen3|thinking|magistral|kimi-k2-thinking|glm-4\\.[5-9]|minimax-m)").containsMatchIn(tail)
    }

    /** The efforts [model] of [p] can use; empty = the model has no effort control (options greyed, nothing sent). */
    fun levels(p: ProviderConfig, model: String): Set<Effort> {
        if (model.isBlank() || EffortMemory.isUnsupported(p, model)) return emptySet()
        val all = Effort.values().toSet()
        return when (p.type) {
            ProviderType.OPENAI, ProviderType.GROQ, ProviderType.CUSTOM -> if (isOpenAiReasoning(model)) all else emptySet()
            ProviderType.OPENROUTER -> if (isOpenRouterReasoning(model)) all else emptySet()
            ProviderType.ANTHROPIC -> if (isClaudeThinking(model)) all else emptySet()
            ProviderType.GEMINI -> if (isGemini25(model) || isGemini3(model)) all else emptySet()
            ProviderType.DEEPSEEK -> if (deepSeekPair(p) != null) all else emptySet()
        }
    }

    private fun openAiLevel(e: Effort) = when (e) { Effort.LOW -> "low"; Effort.MEDIUM -> "medium"; else -> "high" }

    /** Anthropic thinking budget: Low = off, Medium 4096, High 16000, Extra 32000, Max 64000 (kept below the output cap). */
    fun anthropicBudget(model: String, e: Effort): Int? {
        val want = when (e) { Effort.LOW -> return null; Effort.MEDIUM -> 4096; Effort.HIGH -> 16_000; Effort.EXTRA -> 32_000; Effort.MAX -> 64_000 }
        return minOf(want, claudeOutputCap(model) - 4096).coerceAtLeast(1024)
    }

    /** max_tokens for a thinking request: always above the budget (budget + the answer), within the model's cap. */
    fun anthropicMaxTokens(model: String, budget: Int, requested: Int): Int =
        minOf(budget + requested.coerceAtLeast(1024), claudeOutputCap(model)).coerceAtLeast(budget + 1)

    /** Gemini 2.5 thinking budget: Low = off (Pro: 128, it cannot turn thinking off), 4096 / 16384 / 24576 / 32768 (Flash: 24576). */
    fun geminiBudget(model: String, e: Effort): Int {
        val pro = "pro" in m(model)
        return when (e) {
            Effort.LOW -> if (pro) 128 else 0
            Effort.MEDIUM -> 4096
            Effort.HIGH -> 16_384
            Effort.EXTRA -> 24_576
            Effort.MAX -> if (pro) 32_768 else 24_576
        }
    }

    /** The parameters to send for [effort] on [model] of [p]; [EffortPlan.NONE] when unsupported or [effort] is null. */
    fun plan(p: ProviderConfig, model: String, effort: Effort?): EffortPlan {
        if (effort == null || effort !in levels(p, model)) return EffortPlan.NONE
        return when (p.type) {
            ProviderType.OPENAI, ProviderType.GROQ, ProviderType.CUSTOM -> EffortPlan(reasoningEffort =
                if (effort == Effort.MAX && supportsXhigh(model) && !EffortMemory.xhighRejected(p, model)) "xhigh" else openAiLevel(effort))
            ProviderType.OPENROUTER -> EffortPlan(openRouterEffort = openAiLevel(effort))
            ProviderType.ANTHROPIC -> anthropicBudget(model, effort)?.let { EffortPlan(anthropicBudget = it) } ?: EffortPlan.NONE
            ProviderType.GEMINI -> if (isGemini3(model)) EffortPlan(reasoningEffort = if (effort == Effort.LOW) "low" else "high")
                else EffortPlan(geminiBudget = geminiBudget(model, effort))
            ProviderType.DEEPSEEK -> {
                val (chat, reasoner) = deepSeekPair(p) ?: return EffortPlan.NONE
                val target = if (effort.ordinal >= Effort.HIGH.ordinal) reasoner else chat
                if (target.equals(model.trim(), ignoreCase = true)) EffortPlan.NONE else EffortPlan(modelOverride = target)
            }
        }
    }

    /** Adds the plan's OpenAI-compatible fields to a chat/completions body. */
    fun applyOpenAi(plan: EffortPlan, b: JsonObjectBuilder) {
        plan.reasoningEffort?.let { b.put("reasoning_effort", it) }
        plan.openRouterEffort?.let { e -> b.putJsonObject("reasoning") { put("effort", e) } }
        plan.geminiBudget?.let { n ->
            b.putJsonObject("extra_body") { putJsonObject("google") { putJsonObject("thinking_config") { put("thinking_budget", n) } } }
        }
    }

    private val PARAM_WORDS = listOf("reasoning_effort", "reasoning", "thinking", "budget_tokens", "thinking_budget", "thinking_config", "extra_body", "xhigh", "effort")

    /** An HTTP 400/422 whose message names the effort parameter → retry without it. */
    fun isParamRejection(e: LlmException): Boolean {
        val code = e.code ?: Regex("^HTTP (\\d{3})").find(e.message ?: "")?.groupValues?.get(1)?.toIntOrNull()
        if (code != 400 && code != 422) return false
        val msg = (e.message ?: "").lowercase()
        return PARAM_WORDS.any { it in msg }
    }

    /**
     * Runs [send] with the plan for [effort]; when the API rejects the parameter (400 naming it) the request is retried once
     * without it (or, for `xhigh`, with `high`) and the model is remembered in [EffortMemory].
     */
    suspend fun <T> withFallback(p: ProviderConfig, model: String, effort: Effort?, send: suspend (EffortPlan) -> T): T {
        val plan = plan(p, model, effort)
        try {
            return send(plan)
        } catch (e: LlmException) {
            if (!plan.sendsParam || !isParamRejection(e)) throw e
            if (plan.reasoningEffort == "xhigh" && "xhigh" in (e.message ?: "").lowercase()) {
                EffortMemory.markNoXhigh(p, model)
                return send(plan.copy(reasoningEffort = "high"))
            }
            EffortMemory.markUnsupported(p, model)
            return send(plan.copy(reasoningEffort = null, openRouterEffort = null, geminiBudget = null, anthropicBudget = null))
        }
    }
}
