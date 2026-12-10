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
    val anthropicEffort: String? = null,   // v1.3.1: Anthropic `output_config: {effort}` + `thinking: {type: adaptive}` (Claude 4.6+, 5.x, Fable, Mythos)
) {
    /** True when the request carries an effort parameter the API could reject. */
    val sendsParam: Boolean get() = reasoningEffort != null || openRouterEffort != null || geminiBudget != null || anthropicBudget != null || anthropicEffort != null
    /** The same request with every effort parameter removed. */
    fun withoutParams() = copy(reasoningEffort = null, openRouterEffort = null, geminiBudget = null, anthropicBudget = null, anthropicEffort = null)
    companion object { val NONE = EffortPlan() }
}

/** v1.3.1: whether a model takes an effort parameter. UNKNOWN keeps the options enabled (the 400 fallback covers a miss). */
enum class EffortSupport { SUPPORTED, UNKNOWN, UNSUPPORTED }

/**
 * Models whose API rejected the effort parameter (HTTP 400 naming it), plus (v1.3.1) capabilities read from the
 * provider's models endpoint (OpenRouter `supported_parameters`, Anthropic `capabilities`) and the user's "Try anyway"
 * overrides. Persisted through [persist] (SettingsStore) as prefixed keys.
 */
object EffortMemory {
    private val unsupported = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val noXhigh = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val noAnthropicEffort = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val forced = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val caps = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    @Volatile var persist: ((Set<String>) -> Unit)? = null

    fun key(p: ProviderConfig, model: String) = p.id + "|" + model.trim().lowercase()
    fun load(keys: Set<String>) {
        unsupported.clear(); noXhigh.clear(); noAnthropicEffort.clear(); forced.clear(); caps.clear()
        keys.forEach {
            when {
                it.startsWith("x:") -> noXhigh.add(it.removePrefix("x:"))
                it.startsWith("a:") -> noAnthropicEffort.add(it.removePrefix("a:"))
                it.startsWith("f:") -> forced.add(it.removePrefix("f:"))
                it.startsWith("c1:") -> caps[it.removePrefix("c1:")] = true
                it.startsWith("c0:") -> caps[it.removePrefix("c0:")] = false
                else -> unsupported.add(it)
            }
        }
    }
    fun isUnsupported(p: ProviderConfig, model: String) = key(p, model) in unsupported
    fun xhighRejected(p: ProviderConfig, model: String) = key(p, model) in noXhigh
    fun anthropicEffortRejected(p: ProviderConfig, model: String) = key(p, model) in noAnthropicEffort
    fun isForced(p: ProviderConfig, model: String) = key(p, model) in forced
    /** What the provider's models endpoint said (true = takes reasoning/effort), or null when it said nothing. */
    fun cap(p: ProviderConfig, model: String): Boolean? = caps[key(p, model)]
    fun markUnsupported(p: ProviderConfig, model: String) { val k = key(p, model); forced.remove(k); unsupported.add(k); save() }
    fun markNoXhigh(p: ProviderConfig, model: String) { noXhigh.add(key(p, model)); save() }
    fun markNoAnthropicEffort(p: ProviderConfig, model: String) { noAnthropicEffort.add(key(p, model)); save() }
    /** "Try anyway": forget the remembered rejection and send the parameter again even if the capability list lacks it. */
    fun tryAnyway(p: ProviderConfig, model: String) { val k = key(p, model); unsupported.remove(k); noXhigh.remove(k); noAnthropicEffort.remove(k); forced.add(k); save() }
    /** Replaces the capabilities of [p] with [byModel] (model id → takes effort), from a fresh models list. */
    fun setCaps(p: ProviderConfig, byModel: Map<String, Boolean>) {
        val prefix = p.id + "|"
        caps.keys.removeIf { it.startsWith(prefix) }
        byModel.forEach { (m, v) -> caps[key(p, m)] = v }
        save()
    }
    fun clear() { unsupported.clear(); noXhigh.clear(); noAnthropicEffort.clear(); forced.clear(); caps.clear(); save() }
    private fun save() {
        val out = HashSet<String>()
        synchronized(unsupported) { out += unsupported }
        synchronized(noXhigh) { noXhigh.forEach { out += "x:$it" } }
        synchronized(noAnthropicEffort) { noAnthropicEffort.forEach { out += "a:$it" } }
        synchronized(forced) { forced.forEach { out += "f:$it" } }
        caps.forEach { (k, v) -> out += (if (v) "c1:" else "c0:") + k }
        persist?.invoke(out)
    }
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

    /** v1.3.1: an Anthropic model id split into family (fable, mythos, opus, sonnet, haiku, instant or null) and version. */
    data class ClaudeId(val family: String?, val major: Int?, val minor: Int?)

    private val CLAUDE_FAMILIES = setOf("fable", "mythos", "opus", "sonnet", "haiku", "instant")

    /**
     * Parses claude-3-7-sonnet-latest, claude-sonnet-4-5-20250929, claude-opus-5-5, claude-fable-5-1, anthropic/fable-5.1,
     * anthropic.claude-3-5-sonnet-20240620-v1:0 …; null when the id is not an Anthropic model.
     */
    fun claudeId(model: String): ClaudeId? {
        var id = m(model).substringAfter("anthropic.")
        val claude = id.startsWith("claude")
        if (claude) id = id.removePrefix("claude").trimStart('-', '.', '_')
        val tokens = id.split('-', '.', ':', '@', '_').filter { it.isNotEmpty() }
        val family = tokens.firstOrNull { it in CLAUDE_FAMILIES }
        if (!claude && (family == null || tokens.firstOrNull() != family)) return null
        val i = tokens.indexOfFirst { it.length <= 2 && it.all(Char::isDigit) }
        val major = if (i >= 0) tokens[i].toInt() else null
        val minor = if (i >= 0) tokens.getOrNull(i + 1)?.takeIf { it.length <= 2 && it.all(Char::isDigit) }?.toInt() else null
        return ClaudeId(family, major, minor)
    }

    /** Claude models with thinking: 3.7, every 4.x and later, and any Anthropic id whose version cannot be read (future-proof). */
    fun isClaudeThinking(model: String): Boolean {
        val c = claudeId(model) ?: return false
        if (c.family == "instant") return false
        val major = c.major ?: return true
        return major >= 4 || (major == 3 && c.minor == 7)
    }

    /** Older Claude models known to have no thinking (3, 3.5, 2.x, instant). */
    fun isClaudeOld(model: String): Boolean = claudeId(model) != null && !isClaudeThinking(model)

    /**
     * Models that take the newer `output_config.effort` (with adaptive thinking): Fable, Mythos, Claude 5.x+, 4.6+, and ids whose
     * version cannot be read. Others (3.7, 4.0–4.5) use thinking budget_tokens. A rejection falls back to the budget.
     */
    fun claudeTakesEffortParam(model: String): Boolean {
        val c = claudeId(model) ?: return false
        if (!isClaudeThinking(model)) return false
        if (c.family == "fable" || c.family == "mythos") return true
        val major = c.major ?: return true
        return major >= 5 || (major == 4 && (c.minor ?: 0) >= 6)
    }

    private val KNOWN_PLAIN = Regex("^(gpt-4o|chatgpt-4o|gpt-4\\.1|gpt-4-|gpt-4$|gpt-3\\.5|llama|meta-llama|mixtral|mistral-(tiny|small|medium|large)|gemma|text-|davinci|babbage|gemini-(1\\.|2\\.0)|claude-(instant|2|3-haiku|3-sonnet|3-opus|3-5|3\\.5))")

    /** Well-known model families without any reasoning control (greyed without trying). */
    fun isKnownPlain(model: String): Boolean = KNOWN_PLAIN.containsMatchIn(m(model)) || isClaudeOld(model)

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

    /** Pattern guess for [model] of [p]: SUPPORTED, UNSUPPORTED (a well-known plain model) or UNKNOWN. */
    private fun guess(p: ProviderConfig, model: String): EffortSupport {
        val yes = when (p.type) {
            ProviderType.OPENAI, ProviderType.GROQ, ProviderType.CUSTOM -> isOpenAiReasoning(model) || isClaudeThinking(model) || isGemini25(model) || isGemini3(model)
            ProviderType.OPENROUTER -> isOpenRouterReasoning(model)
            ProviderType.ANTHROPIC -> isClaudeThinking(model)
            ProviderType.GEMINI -> isGemini25(model) || isGemini3(model)
            ProviderType.DEEPSEEK -> deepSeekPair(p) != null
        }
        return when { yes -> EffortSupport.SUPPORTED; isKnownPlain(model) -> EffortSupport.UNSUPPORTED; else -> EffortSupport.UNKNOWN }
    }

    /**
     * v1.3.1: whether [model] of [p] takes an effort parameter. Order: a remembered 400 → the provider's capability list
     * (OpenRouter `supported_parameters`, Anthropic `capabilities`) → the id pattern. Unknown ≠ unsupported: UNKNOWN keeps the
     * options enabled and sends the parameter (a 400 naming it is retried without it and remembered). "Try anyway" turns a
     * known UNSUPPORTED into UNKNOWN.
     */
    fun support(p: ProviderConfig, model: String): EffortSupport {
        if (model.isBlank() || EffortMemory.isUnsupported(p, model)) return EffortSupport.UNSUPPORTED
        if (p.type == ProviderType.DEEPSEEK) return if (deepSeekPair(p) != null) EffortSupport.SUPPORTED else EffortSupport.UNSUPPORTED
        val forced = EffortMemory.isForced(p, model)
        EffortMemory.cap(p, model)?.let { return if (it) EffortSupport.SUPPORTED else if (forced) EffortSupport.UNKNOWN else EffortSupport.UNSUPPORTED }
        val g = guess(p, model)
        return if (g == EffortSupport.UNSUPPORTED && forced) EffortSupport.UNKNOWN else g
    }

    /** The efforts [model] of [p] can use; empty = known to have no effort control (options greyed, nothing sent). */
    fun levels(p: ProviderConfig, model: String): Set<Effort> =
        if (support(p, model) == EffortSupport.UNSUPPORTED) emptySet() else Effort.values().toSet()

    /**
     * Capabilities in a models-endpoint response: OpenRouter-style `supported_parameters` (reasoning / include_reasoning /
     * reasoning_effort) or Anthropic-style `capabilities.effort.supported` / `capabilities.thinking.supported`.
     * Only models whose entry says something are returned.
     */
    fun parseCaps(body: JsonElement): Map<String, Boolean> {
        val arr = ((body as? JsonObject)?.get("data") as? JsonArray) ?: ((body as? JsonObject)?.get("models") as? JsonArray) ?: (body as? JsonArray) ?: return emptyMap()
        val out = LinkedHashMap<String, Boolean>()
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            val id = ((o["id"] ?: o["name"]) as? JsonPrimitive)?.contentOrNull?.removePrefix("models/") ?: continue
            val params = o["supported_parameters"] as? JsonArray
            if (params != null) {
                val names = params.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }
                out[id] = names.any { it == "reasoning" || it == "include_reasoning" || it == "reasoning_effort" }
                continue
            }
            val capsObj = o["capabilities"] as? JsonObject ?: continue
            fun sup(k: String) = ((capsObj[k] as? JsonObject)?.get("supported") as? JsonPrimitive)?.booleanOrNull ?: (capsObj[k] as? JsonPrimitive)?.booleanOrNull
            val v = sup("effort").takeIf { it == true } ?: sup("thinking") ?: sup("effort") ?: sup("reasoning")
            if (v != null) out[id] = v
        }
        return out
    }

    private fun openAiLevel(e: Effort) = when (e) { Effort.LOW -> "low"; Effort.MEDIUM -> "medium"; else -> "high" }

    /** `output_config.effort` value: Low/Medium/High as named, Extra → xhigh, Max → max (both → high once the model rejected them). */
    fun anthropicEffortLevel(p: ProviderConfig, model: String, e: Effort): String = when (e) {
        Effort.LOW -> "low"; Effort.MEDIUM -> "medium"; Effort.HIGH -> "high"
        Effort.EXTRA -> if (EffortMemory.xhighRejected(p, model)) "high" else "xhigh"
        Effort.MAX -> if (EffortMemory.xhighRejected(p, model)) "high" else "max"
    }

    /** max_tokens with adaptive thinking: room for thinking at high levels, within the model's cap. */
    fun anthropicAdaptiveMaxTokens(model: String, level: String, requested: Int): Int {
        val want = when (level) { "low" -> requested; "medium" -> maxOf(requested, 16_000); "high" -> maxOf(requested, 32_000); else -> 64_000 }
        return minOf(want, claudeOutputCap(model)).coerceAtLeast(1024)
    }

    private fun anthropicBudgetPlan(model: String, e: Effort) = anthropicBudget(model, e)?.let { EffortPlan(anthropicBudget = it) } ?: EffortPlan.NONE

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
            ProviderType.ANTHROPIC -> if (claudeTakesEffortParam(model) && !EffortMemory.anthropicEffortRejected(p, model)) EffortPlan(anthropicEffort = anthropicEffortLevel(p, model, effort))
                else anthropicBudgetPlan(model, effort)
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

    private val PARAM_WORDS = listOf("reasoning_effort", "reasoning", "thinking", "budget_tokens", "thinking_budget", "thinking_config", "extra_body", "xhigh", "effort", "output_config", "adaptive")

    /** An HTTP 400/422 whose message names the effort parameter → retry without it. */
    fun isParamRejection(e: LlmException): Boolean {
        val code = e.code ?: Regex("^HTTP (\\d{3})").find(e.message ?: "")?.groupValues?.get(1)?.toIntOrNull()
        if (code != 400 && code != 422) return false
        val msg = (e.message ?: "").lowercase()
        return PARAM_WORDS.any { it in msg }
    }

    /**
     * The next, weaker plan after the API rejected [plan] (400 naming the parameter): `xhigh` → `high`; Anthropic
     * `output_config.effort` → thinking budget_tokens; anything else → no parameter at all (model remembered as unsupported).
     */
    fun downgrade(p: ProviderConfig, model: String, effort: Effort?, plan: EffortPlan, e: LlmException): EffortPlan {
        val msg = (e.message ?: "").lowercase()
        if (plan.reasoningEffort == "xhigh" && "xhigh" in msg) { EffortMemory.markNoXhigh(p, model); return plan.copy(reasoningEffort = "high") }
        plan.anthropicEffort?.let { v ->
            if (v == "xhigh" || v == "max") { EffortMemory.markNoXhigh(p, model); return plan.copy(anthropicEffort = "high") }
            EffortMemory.markNoAnthropicEffort(p, model)
            val budget = if (effort != null) anthropicBudgetPlan(model, effort) else EffortPlan.NONE
            return plan.copy(anthropicEffort = null, anthropicBudget = budget.anthropicBudget)
        }
        EffortMemory.markUnsupported(p, model)
        return plan.withoutParams()
    }

    /**
     * Runs [send] with the plan for [effort]; when the API rejects the parameter (400 naming it) the request is retried with
     * a weaker plan ([downgrade]) — at most a few times — and what was rejected is remembered in [EffortMemory].
     */
    suspend fun <T> withFallback(p: ProviderConfig, model: String, effort: Effort?, send: suspend (EffortPlan) -> T): T {
        var plan = plan(p, model, effort)
        repeat(3) {
            try {
                return send(plan)
            } catch (e: LlmException) {
                if (!plan.sendsParam || !isParamRejection(e)) throw e
                plan = downgrade(p, model, effort, plan, e)
            }
        }
        return send(plan)
    }
}
