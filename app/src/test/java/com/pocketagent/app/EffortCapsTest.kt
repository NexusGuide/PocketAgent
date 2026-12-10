package com.pocketagent.app

import com.pocketagent.app.llm.*
import com.pocketagent.app.data.AppJson
import com.pocketagent.app.util.VoiceLang
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** v1.3.1: effort capabilities from the models endpoint, unknown → enabled, future Anthropic ids, voice intent extras. */
class EffortCapsTest {
    private fun prov(type: ProviderType, model: String, id: String = type.name.lowercase()) =
        ProviderConfig(id = id, name = type.label, type = type, baseUrl = type.defaultBaseUrl, apiKey = "k", model = model)

    @Before fun reset() { EffortMemory.persist = null; EffortMemory.load(emptySet()) }

    private val orModels = """{"data":[
        {"id":"meta/muse-ember-1.1:free","supported_parameters":["max_tokens","temperature","reasoning","include_reasoning"]},
        {"id":"openai/o4-mini","supported_parameters":["tools","reasoning_effort"]},
        {"id":"mistralai/some-model","supported_parameters":["tools","temperature"]},
        {"id":"x/no-info"}]}"""

    @Test fun parsesSupportedParameters() {
        val caps = EffortMap.parseCaps(AppJson.parseToJsonElement(orModels))
        assertEquals(true, caps["meta/muse-ember-1.1:free"])
        assertEquals(true, caps["openai/o4-mini"])
        assertEquals(false, caps["mistralai/some-model"])
        assertFalse(caps.containsKey("x/no-info"))
        // Anthropic-style capabilities
        val an = EffortMap.parseCaps(AppJson.parseToJsonElement("""{"data":[{"id":"claude-fable-5-1","capabilities":{"effort":{"supported":true}}},{"id":"claude-3-haiku","capabilities":{"thinking":{"supported":false}}}]}"""))
        assertEquals(true, an["claude-fable-5-1"]); assertEquals(false, an["claude-3-haiku"])
    }

    @Test fun capabilitiesDecideBeforePatterns() {
        val p = prov(ProviderType.OPENROUTER, "meta/muse-ember-1.1:free")
        assertEquals(EffortSupport.UNKNOWN, EffortMap.support(p, "meta/muse-ember-1.1:free"))
        EffortMemory.setCaps(p, EffortMap.parseCaps(AppJson.parseToJsonElement(orModels)))
        assertEquals(EffortSupport.SUPPORTED, EffortMap.support(p, "meta/muse-ember-1.1:free"))
        assertEquals(EffortSupport.UNSUPPORTED, EffortMap.support(p, "mistralai/some-model"))
        assertTrue(EffortMap.levels(p, "mistralai/some-model").isEmpty())
        assertEquals("medium", EffortMap.plan(p, "meta/muse-ember-1.1:free", Effort.MEDIUM).openRouterEffort)
        // persisted and reloaded
        var saved: Set<String> = emptySet(); EffortMemory.persist = { saved = it }
        EffortMemory.setCaps(p, mapOf("a/b" to true)); EffortMemory.load(saved)
        assertEquals(true, EffortMemory.cap(p, "a/b")); assertNull(EffortMemory.cap(p, "meta/muse-ember-1.1:free"))
    }

    @Test fun unknownIsEnabledAndSendsTheParam() {
        val p = prov(ProviderType.OPENROUTER, "x")
        assertEquals(EffortSupport.UNKNOWN, EffortMap.support(p, "meta/muse-ember-1.1:free"))
        assertEquals(Effort.values().toSet(), EffortMap.levels(p, "meta/muse-ember-1.1:free"))
        assertTrue(EffortMap.plan(p, "meta/muse-ember-1.1:free", Effort.HIGH).sendsParam)
        val o = prov(ProviderType.OPENAI, "x")
        assertEquals(EffortSupport.UNKNOWN, EffortMap.support(o, "my-new-model"))
        assertEquals("high", EffortMap.plan(o, "my-new-model", Effort.HIGH).reasoningEffort)
        // known plain stays greyed
        assertEquals(EffortSupport.UNSUPPORTED, EffortMap.support(o, "gpt-4o-mini"))
        assertEquals(EffortSupport.UNSUPPORTED, EffortMap.support(o, ""))
    }

    @Test fun unknownRejectedIsRememberedAndTryAnywayClearsIt() = runBlocking {
        val p = prov(ProviderType.OPENAI, "x")
        var calls = 0
        val r = EffortMap.withFallback(p, "my-new-model", Effort.HIGH) { plan -> calls++; if (plan.sendsParam) throw LlmException("HTTP 400: Unsupported parameter: 'reasoning_effort'", 400); "ok" }
        assertEquals("ok", r); assertEquals(2, calls)
        assertEquals(EffortSupport.UNSUPPORTED, EffortMap.support(p, "my-new-model"))
        EffortMemory.tryAnyway(p, "my-new-model")
        assertEquals(EffortSupport.UNKNOWN, EffortMap.support(p, "my-new-model"))
        // try anyway also overrides a capability list that lacks it, and for a known plain model
        val or = prov(ProviderType.OPENROUTER, "x"); EffortMemory.setCaps(or, mapOf("a/b" to false))
        EffortMemory.tryAnyway(or, "a/b"); assertEquals(EffortSupport.UNKNOWN, EffortMap.support(or, "a/b"))
        EffortMemory.tryAnyway(p, "gpt-4o"); assertEquals(EffortSupport.UNKNOWN, EffortMap.support(p, "gpt-4o"))
    }

    @Test fun gemini3xIncludingFlashLiteIsSupported() {
        val g = prov(ProviderType.GEMINI, "gemini-3.1-flash-lite")
        assertEquals(EffortSupport.SUPPORTED, EffortMap.support(g, "gemini-3.1-flash-lite"))
        assertEquals(EffortSupport.SUPPORTED, EffortMap.support(g, "gemini-3.1-flash-lite-preview"))
        assertEquals(EffortSupport.SUPPORTED, EffortMap.support(prov(ProviderType.OPENROUTER, "x"), "google/gemini-3.1-flash-lite-preview"))
        assertEquals("low", EffortMap.plan(g, "gemini-3.1-flash-lite", Effort.LOW).reasoningEffort)
    }

    @Test fun futureAnthropicIdsAreThinkingCapable() {
        for (id in listOf("anthropic/fable-5.1", "claude-fable-5-1", "claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5", "claude-mythos-5-2", "fable-5.2", "claude-opus-4-6", "claude-sonnet-4-5-20250929", "claude-3-7-sonnet-latest", "claude-next"))
            assertTrue(id, EffortMap.isClaudeThinking(id))
        for (id in listOf("claude-3-5-haiku-latest", "claude-3-haiku-20240307", "claude-2.1", "claude-instant-1.2", "anthropic.claude-3-5-sonnet-20240620-v1:0"))
            assertFalse(id, EffortMap.isClaudeThinking(id))
        assertEquals(EffortSupport.SUPPORTED, EffortMap.support(prov(ProviderType.OPENROUTER, "x"), "anthropic/fable-5.1"))
        assertEquals(EffortSupport.SUPPORTED, EffortMap.support(prov(ProviderType.ANTHROPIC, "x"), "claude-opus-5-5"))
        assertEquals(EffortMap.ClaudeId("fable", 5, 1), EffortMap.claudeId("anthropic/fable-5.1"))
        assertEquals(EffortMap.ClaudeId("sonnet", 4, 5), EffortMap.claudeId("claude-sonnet-4-5-20250929"))
    }

    @Test fun newerAnthropicModelsUseOutputConfigEffort() {
        val p = prov(ProviderType.ANTHROPIC, "claude-fable-5-1")
        assertTrue(EffortMap.claudeTakesEffortParam("claude-fable-5-1"))
        assertTrue(EffortMap.claudeTakesEffortParam("claude-sonnet-5-5"))
        assertTrue(EffortMap.claudeTakesEffortParam("claude-opus-4-6"))
        assertFalse(EffortMap.claudeTakesEffortParam("claude-sonnet-4-5"))
        assertEquals("xhigh", EffortMap.plan(p, "claude-fable-5-1", Effort.EXTRA).anthropicEffort)
        assertEquals("max", EffortMap.plan(p, "claude-fable-5-1", Effort.MAX).anthropicEffort)
        assertEquals("low", EffortMap.plan(p, "claude-fable-5-1", Effort.LOW).anthropicEffort)
        val body = AnthropicClient(p).buildBody(LlmRequest("claude-fable-5-1", "", listOf(LlmMessage("user", "hi")), maxTokens = 8192, effort = Effort.HIGH),
            EffortMap.plan(p, "claude-fable-5-1", Effort.HIGH))
        assertEquals("high", body["output_config"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
        assertEquals("adaptive", body["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertNull(body["thinking"]!!.jsonObject["budget_tokens"])
        assertTrue(body["max_tokens"]!!.jsonPrimitive.int >= 8192)
    }

    @Test fun anthropicEffortFallsBackToHighThenBudgetThenNothing() = runBlocking {
        val p = prov(ProviderType.ANTHROPIC, "claude-opus-5-5")
        val seen = mutableListOf<EffortPlan>()
        val r = EffortMap.withFallback(p, "claude-opus-5-5", Effort.MAX) { plan ->
            seen += plan
            when {
                plan.anthropicEffort != null -> throw LlmException("HTTP 400: output_config.effort: Extra inputs are not permitted", 400)
                plan.anthropicBudget != null -> throw LlmException("HTTP 400: thinking: not supported", 400)
                else -> "ok"
            }
        }
        assertEquals("ok", r)
        assertEquals(listOf("max", "high", null, null), seen.map { it.anthropicEffort })
        assertNotNull(seen[2].anthropicBudget); assertFalse(seen[3].sendsParam)
        assertTrue(EffortMemory.anthropicEffortRejected(p, "claude-opus-5-5"))
        assertTrue(EffortMemory.isUnsupported(p, "claude-opus-5-5"))
    }

    // ---- voice ----
    @Test fun voiceExtrasCarryLanguageAndDetection() {
        val fa = VoiceLang.extras(VoiceLang.FA, 34, "com.pocketagent.app", detect = true)
        assertEquals("fa-IR", fa["android.speech.extra.LANGUAGE"]); assertEquals("fa-IR", fa["android.speech.extra.LANGUAGE_PREFERENCE"])
        assertEquals("free_form", fa["android.speech.extra.LANGUAGE_MODEL"])
        assertArrayEquals(arrayOf("en-US"), fa["android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES"] as Array<*>)
        assertEquals(true, fa["android.speech.extra.ENABLE_LANGUAGE_DETECTION"])
        assertEquals(listOf("fa-IR", "en-US"), fa["android.speech.extra.LANGUAGE_DETECTION_ALLOWED_LANGUAGES"])
        assertEquals("balanced", fa["android.speech.extra.ENABLE_LANGUAGE_SWITCH"])
        assertEquals("com.pocketagent.app", fa["calling_package"])
        val old = VoiceLang.extras(VoiceLang.FA, 30, "p", detect = true)
        assertFalse(old.containsKey("android.speech.extra.ENABLE_LANGUAGE_DETECTION"))
        val fixed = VoiceLang.extras(VoiceLang.EN, 34, "p", detect = false)
        assertEquals("en-US", fixed["android.speech.extra.LANGUAGE"]); assertFalse(fixed.containsKey("android.speech.extra.ENABLE_LANGUAGE_DETECTION"))
    }

    @Test fun voiceDefaultsToPersianAndPrefersGoogleRecognizer() {
        assertEquals(VoiceLang.FA, VoiceLang.tag("auto", "fa", "en"))
        assertEquals(VoiceLang.FA, VoiceLang.tag("auto", "system", "fa"))
        assertEquals(VoiceLang.FA, VoiceLang.tag("auto", "system", "de"))
        assertEquals(VoiceLang.EN, VoiceLang.tag("auto", "system", "en"))
        assertEquals(VoiceLang.EN, VoiceLang.tag("en", "fa", "fa"))
        assertEquals("en", VoiceLang.toggled(VoiceLang.FA)); assertEquals("fa", VoiceLang.toggled(VoiceLang.EN))
        val svc = listOf("com.miui.voiceassist" to "X", "com.google.android.tts" to "T", "com.google.android.googlequicksearchbox" to "G")
        assertEquals("com.google.android.googlequicksearchbox" to "G", VoiceLang.pickService(svc))
        assertNull(VoiceLang.pickService(listOf("com.miui.voiceassist" to "X")))
        assertEquals("whisper-1", VoiceLang.cloudModel("OPENAI")); assertEquals("whisper-large-v3-turbo", VoiceLang.cloudModel("GROQ")); assertNull(VoiceLang.cloudModel("ANTHROPIC"))
    }
}
