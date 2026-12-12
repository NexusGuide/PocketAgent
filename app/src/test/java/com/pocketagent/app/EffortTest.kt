package com.pocketagent.app

import com.pocketagent.app.llm.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** v1.3: effort mapping per provider, the 400 fallback (retry once without the parameter, remembered per model), step budget. */
class EffortTest {
    private fun prov(type: ProviderType, model: String, models: List<String> = emptyList(), base: String = type.defaultBaseUrl) =
        ProviderConfig(id = "p-" + type.name.lowercase(), type = type, name = type.label, baseUrl = base, apiKey = "k", model = model, models = models)

    @Before fun reset() { EffortMemory.persist = null; EffortMemory.load(emptySet()) }

    // ---- effort keys / step budget ----
    @Test fun keysRoundTripAndDefaultMedium() {
        Effort.values().forEach { assertEquals(it, Effort.of(it.key)) }
        assertEquals(Effort.MEDIUM, Effort.of(null)); assertEquals(Effort.MEDIUM, Effort.of("bogus"))
    }

    @Test fun stepBudgetGrowsOnlyForExtraAndMax() {
        assertEquals(50, Effort.stepBudget(50, Effort.LOW, false))
        assertEquals(50, Effort.stepBudget(50, Effort.HIGH, false))
        assertEquals(62, Effort.stepBudget(50, Effort.EXTRA, false))
        assertEquals(75, Effort.stepBudget(50, Effort.MAX, false))
        assertEquals(300, Effort.stepBudget(200, Effort.MAX, false))
        assertEquals(30, Effort.stepBudget(50, Effort.MEDIUM, true))
        assertEquals(40, Effort.stepBudget(50, Effort.EXTRA, true))
        assertEquals(50, Effort.stepBudget(50, Effort.MAX, true))
    }

    // ---- OpenAI ----
    @Test fun openAiReasoningModelsGetReasoningEffort() {
        val p = prov(ProviderType.OPENAI, "o4-mini")
        assertEquals("low", EffortMap.plan(p, "o4-mini", Effort.LOW).reasoningEffort)
        assertEquals("medium", EffortMap.plan(p, "o4-mini", Effort.MEDIUM).reasoningEffort)
        assertEquals("high", EffortMap.plan(p, "o4-mini", Effort.HIGH).reasoningEffort)
        assertEquals("high", EffortMap.plan(p, "o4-mini", Effort.EXTRA).reasoningEffort)
        assertEquals("high", EffortMap.plan(p, "o4-mini", Effort.MAX).reasoningEffort)
        assertEquals("high", EffortMap.plan(p, "gpt-5", Effort.MAX).reasoningEffort)
        assertEquals("xhigh", EffortMap.plan(p, "gpt-5.2", Effort.MAX).reasoningEffort)
        assertEquals("xhigh", EffortMap.plan(p, "gpt-5.1-codex-max", Effort.MAX).reasoningEffort)
        assertEquals("high", EffortMap.plan(p, "gpt-5.2", Effort.EXTRA).reasoningEffort)
    }

    @Test fun nonReasoningModelsSendNothingAndAreGreyed() {
        val p = prov(ProviderType.OPENAI, "gpt-4o-mini")
        assertTrue(EffortMap.levels(p, "gpt-4o-mini").isEmpty())
        assertEquals(EffortPlan.NONE, EffortMap.plan(p, "gpt-4o-mini", Effort.MAX))
        assertTrue(EffortMap.levels(prov(ProviderType.GROQ, "llama-3.3-70b-versatile"), "llama-3.3-70b-versatile").isEmpty())
        assertTrue(EffortMap.levels(prov(ProviderType.CUSTOM, "llama3.1"), "llama3.1").isEmpty())
        assertEquals(EffortPlan.NONE, EffortMap.plan(prov(ProviderType.OPENAI, "o3"), "o3", null))
        assertEquals("high", EffortMap.plan(prov(ProviderType.GROQ, "openai/gpt-oss-120b"), "openai/gpt-oss-120b", Effort.HIGH).reasoningEffort)
    }

    @Test fun openAiBodyCarriesReasoningEffort() {
        val p = prov(ProviderType.OPENAI, "o3")
        val req = LlmRequest("o3", "sys", listOf(LlmMessage("user", "hi")), effort = Effort.HIGH)
        val body = OpenAiCompatClient(p).buildBody(req, true, EffortMap.plan(p, "o3", Effort.HIGH))
        assertEquals("high", body["reasoning_effort"]!!.jsonPrimitive.content)
        assertNull(body["reasoning"])
        val plain = OpenAiCompatClient(p).buildBody(req, true)
        assertNull(plain["reasoning_effort"])
    }

    // ---- OpenRouter ----
    @Test fun openRouterUsesReasoningObject() {
        val p = prov(ProviderType.OPENROUTER, "anthropic/claude-sonnet-4.5")
        val plan = EffortMap.plan(p, "anthropic/claude-sonnet-4.5", Effort.EXTRA)
        assertEquals("high", plan.openRouterEffort); assertNull(plan.reasoningEffort)
        val body = OpenAiCompatClient(p).buildBody(LlmRequest(p.model, "", listOf(LlmMessage("user", "x"))), true, plan)
        assertEquals("high", body["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
        assertNull(body["reasoning_effort"])
        assertEquals("low", EffortMap.plan(p, "openai/o4-mini", Effort.LOW).openRouterEffort)
        assertEquals("medium", EffortMap.plan(p, "deepseek/deepseek-r1", Effort.MEDIUM).openRouterEffort)
        assertTrue(EffortMap.levels(p, "openai/gpt-4o-mini").isEmpty())
    }

    // ---- Anthropic ----
    @Test fun anthropicBudgets() {
        val p = prov(ProviderType.ANTHROPIC, "claude-sonnet-4-5")
        assertEquals(EffortPlan.NONE, EffortMap.plan(p, "claude-sonnet-4-5", Effort.LOW))
        assertEquals(4096, EffortMap.plan(p, "claude-sonnet-4-5", Effort.MEDIUM).anthropicBudget)
        assertEquals(16_000, EffortMap.plan(p, "claude-sonnet-4-5", Effort.HIGH).anthropicBudget)
        assertEquals(32_000, EffortMap.plan(p, "claude-sonnet-4-5", Effort.EXTRA).anthropicBudget)
        // Max 64000 is kept below the 64k output cap so the answer still fits
        val max = EffortMap.plan(p, "claude-sonnet-4-5", Effort.MAX).anthropicBudget!!
        assertTrue(max in 32_001..63_999)
        // Opus 4.1 caps output at 32k
        assertTrue(EffortMap.plan(p, "claude-opus-4-1", Effort.MAX).anthropicBudget!! < 32_000)
        assertTrue(EffortMap.levels(p, "claude-3-5-haiku-latest").isEmpty())
        assertTrue(EffortMap.levels(p, "claude-3-7-sonnet-latest").isNotEmpty())
    }

    @Test fun anthropicBodyEnablesThinkingWithMaxTokensAboveBudgetAndNoTemperature() {
        val p = prov(ProviderType.ANTHROPIC, "claude-sonnet-4-5")
        val c = AnthropicClient(p)
        for (e in listOf(Effort.MEDIUM, Effort.HIGH, Effort.EXTRA, Effort.MAX)) {
            val req = LlmRequest("claude-sonnet-4-5", "sys", listOf(LlmMessage("user", "hi")), maxTokens = 8192, effort = e)
            val body = c.buildBody(req, EffortMap.plan(p, req.model, e))
            val th = body["thinking"]!!.jsonObject
            assertEquals("enabled", th["type"]!!.jsonPrimitive.content)
            val budget = th["budget_tokens"]!!.jsonPrimitive.int
            assertTrue("max_tokens > budget for $e", body["max_tokens"]!!.jsonPrimitive.int > budget)
            assertTrue(body["max_tokens"]!!.jsonPrimitive.int <= 64_000)
            assertNull(body["temperature"])
        }
        val low = c.buildBody(LlmRequest("claude-sonnet-4-5", "", listOf(LlmMessage("user", "hi")), effort = Effort.LOW), EffortMap.plan(p, "claude-sonnet-4-5", Effort.LOW))
        assertNull(low["thinking"]); assertEquals(8192, low["max_tokens"]!!.jsonPrimitive.int)
    }

    @Test fun anthropicThinkingSkippedWhenOpenToolTurnHasNoThinkingBlocks() {
        val p = prov(ProviderType.ANTHROPIC, "claude-sonnet-4-5")
        val c = AnthropicClient(p)
        val plan = EffortMap.plan(p, p.model, Effort.HIGH)
        val noThink = listOf(LlmMessage("user", "go"), LlmMessage("assistant", "", listOf(ToolCall("t1", "read_file", "{}"))), LlmMessage("tool", "ok", toolCallId = "t1"))
        assertNull(c.buildBody(LlmRequest(p.model, "", noThink), plan)["thinking"])
        val blocks = """[{"type":"thinking","thinking":"hmm","signature":"sig"}]"""
        val withThink = listOf(LlmMessage("user", "go"), LlmMessage("assistant", "", listOf(ToolCall("t1", "read_file", "{}", thinking = blocks))), LlmMessage("tool", "ok", toolCallId = "t1"))
        val body = c.buildBody(LlmRequest(p.model, "", withThink), plan)
        assertNotNull(body["thinking"])
        val asst = body["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals("thinking", asst[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("sig", asst[0].jsonObject["signature"]!!.jsonPrimitive.content)
        assertEquals("tool_use", asst[1].jsonObject["type"]!!.jsonPrimitive.content)
        // a new user message closes the tool turn: thinking allowed again
        assertNotNull(c.buildBody(LlmRequest(p.model, "", noThink + LlmMessage("user", "next")), plan)["thinking"])
    }

    // ---- DeepSeek ----
    @Test fun deepSeekSwitchesBetweenChatAndReasoner() {
        val p = prov(ProviderType.DEEPSEEK, "deepseek-chat", listOf("deepseek-chat", "deepseek-reasoner"))
        assertEquals(EffortPlan.NONE, EffortMap.plan(p, "deepseek-chat", Effort.LOW))
        assertEquals(EffortPlan.NONE, EffortMap.plan(p, "deepseek-chat", Effort.MEDIUM))
        assertEquals("deepseek-reasoner", EffortMap.plan(p, "deepseek-chat", Effort.HIGH).modelOverride)
        assertEquals("deepseek-reasoner", EffortMap.plan(p, "deepseek-chat", Effort.MAX).modelOverride)
        assertEquals("deepseek-chat", EffortMap.plan(p, "deepseek-reasoner", Effort.LOW).modelOverride)
        assertFalse(EffortMap.plan(p, "deepseek-chat", Effort.MAX).sendsParam)
        val body = OpenAiCompatClient(p).buildBody(LlmRequest("deepseek-chat", "", listOf(LlmMessage("user", "x"))), true, EffortMap.plan(p, "deepseek-chat", Effort.HIGH))
        assertEquals("deepseek-reasoner", body["model"]!!.jsonPrimitive.content)
        assertNull(body["reasoning_effort"])
        // no reasoner configured → ignored, greyed
        val only = prov(ProviderType.DEEPSEEK, "deepseek-chat")
        assertTrue(EffortMap.levels(only, "deepseek-chat").isEmpty())
        assertEquals(EffortPlan.NONE, EffortMap.plan(only, "deepseek-chat", Effort.MAX))
    }

    @Test fun deepSeekReasoningEchoedOnlyWithinOpenTurn() {
        val p = prov(ProviderType.DEEPSEEK, "deepseek-reasoner", listOf("deepseek-chat", "deepseek-reasoner"))
        val msgs = listOf(
            LlmMessage("user", "a"), LlmMessage("assistant", "", listOf(ToolCall("1", "x", "{}", thinking = "old"))), LlmMessage("tool", "r", toolCallId = "1"),
            LlmMessage("assistant", "done"), LlmMessage("user", "b"),
            LlmMessage("assistant", "", listOf(ToolCall("2", "x", "{}", thinking = "new"))), LlmMessage("tool", "r", toolCallId = "2"))
        val arr = OpenAiCompatClient(p).buildBody(LlmRequest("deepseek-reasoner", "", msgs), true)["messages"]!!.jsonArray
        val withReason = arr.filter { it.jsonObject["reasoning_content"] != null }
        assertEquals(1, withReason.size)
        assertEquals("new", withReason[0].jsonObject["reasoning_content"]!!.jsonPrimitive.content)
    }

    // ---- Gemini ----
    @Test fun geminiThinkingBudget() {
        val p = prov(ProviderType.GEMINI, "gemini-2.5-flash")
        assertEquals(0, EffortMap.plan(p, "gemini-2.5-flash", Effort.LOW).geminiBudget)
        assertEquals(128, EffortMap.plan(p, "gemini-2.5-pro", Effort.LOW).geminiBudget)
        assertEquals(4096, EffortMap.plan(p, "gemini-2.5-flash", Effort.MEDIUM).geminiBudget)
        assertEquals(16_384, EffortMap.plan(p, "gemini-2.5-flash", Effort.HIGH).geminiBudget)
        assertEquals(24_576, EffortMap.plan(p, "gemini-2.5-flash", Effort.MAX).geminiBudget)
        assertEquals(32_768, EffortMap.plan(p, "gemini-2.5-pro", Effort.MAX).geminiBudget)
        val body = OpenAiCompatClient(p).buildBody(LlmRequest(p.model, "", listOf(LlmMessage("user", "x"))), true, EffortMap.plan(p, p.model, Effort.HIGH))
        assertEquals(16_384, body["extra_body"]!!.jsonObject["google"]!!.jsonObject["thinking_config"]!!.jsonObject["thinking_budget"]!!.jsonPrimitive.int)
        assertEquals("high", EffortMap.plan(p, "gemini-3-pro-preview", Effort.MAX).reasoningEffort)
        assertTrue(EffortMap.levels(p, "gemini-2.0-flash").isEmpty())
    }

    // ---- usage ----
    @Test fun usageCountsReasoningTokens() {
        val oa = buildJsonObject { put("prompt_tokens", 100); put("completion_tokens", 500); put("total_tokens", 600); putJsonObject("completion_tokens_details") { put("reasoning_tokens", 400) } }
        assertEquals(Triple(100L, 500L, 400L), LlmUsage.read(oa))
        // Gemini: thoughts only in total_tokens
        val gm = buildJsonObject { put("prompt_tokens", 100); put("completion_tokens", 50); put("total_tokens", 950) }
        assertEquals(850L, LlmUsage.read(gm)!!.second)
        assertNull(LlmUsage.read(buildJsonObject { }))
    }

    // ---- 400 fallback ----
    @Test fun paramRejectionDetection() {
        assertTrue(EffortMap.isParamRejection(LlmException("HTTP 400: {\"error\":{\"message\":\"Unrecognized request argument supplied: reasoning_effort\"}}", 400)))
        assertTrue(EffortMap.isParamRejection(LlmException("HTTP 400: thinking: budget_tokens must be ≥ 1024", 400)))
        assertFalse(EffortMap.isParamRejection(LlmException("HTTP 400: messages: field required", 400)))
        assertFalse(EffortMap.isParamRejection(LlmException("HTTP 500: reasoning_effort", 500)))
        assertFalse(EffortMap.isParamRejection(LlmException("HTTP 401: invalid key", 401)))
    }

    @Test fun fallbackRetriesOnceWithoutParamAndRemembers() = runBlocking {
        val p = prov(ProviderType.OPENAI, "o3")
        val seen = mutableListOf<EffortPlan>()
        var persisted: Set<String>? = null
        EffortMemory.persist = { persisted = it }
        val r = EffortMap.withFallback(p, "o3", Effort.HIGH) { plan ->
            seen += plan
            if (plan.reasoningEffort != null) throw LlmException("HTTP 400: reasoning_effort is not supported with this model", 400)
            "ok"
        }
        assertEquals("ok", r)
        assertEquals(2, seen.size)
        assertEquals("high", seen[0].reasoningEffort); assertFalse(seen[1].sendsParam)
        assertTrue(EffortMemory.isUnsupported(p, "o3"))
        assertTrue(persisted!!.contains(EffortMemory.key(p, "o3")))
        // remembered: next request sends nothing and the picker greys the options
        assertTrue(EffortMap.levels(p, "o3").isEmpty())
        assertEquals(EffortPlan.NONE, EffortMap.plan(p, "o3", Effort.HIGH))
    }

    @Test fun fallbackDoesNotSwallowOtherErrors() = runBlocking {
        val p = prov(ProviderType.OPENAI, "o3")
        var calls = 0
        try {
            EffortMap.withFallback(p, "o3", Effort.HIGH) { calls++; throw LlmException("HTTP 400: messages too long", 400) }
            fail("should throw")
        } catch (e: LlmException) { assertEquals(1, calls) }
        assertFalse(EffortMemory.isUnsupported(p, "o3"))
        // no param sent → never retried
        calls = 0
        try { EffortMap.withFallback(p, "gpt-4o", Effort.HIGH) { calls++; throw LlmException("HTTP 400: reasoning_effort", 400) }; fail() } catch (e: LlmException) { assertEquals(1, calls) }
    }

    @Test fun xhighRejectedFallsBackToHigh() = runBlocking {
        val p = prov(ProviderType.OPENAI, "gpt-5.2")
        val seen = mutableListOf<String?>()
        EffortMap.withFallback(p, "gpt-5.2", Effort.MAX) { plan ->
            seen += plan.reasoningEffort
            if (plan.reasoningEffort == "xhigh") throw LlmException("HTTP 400: Invalid value: 'xhigh'. Supported values are: 'low', 'medium', and 'high'.", 400)
            "ok"
        }
        assertEquals(listOf("xhigh", "high"), seen)
        assertEquals("high", EffortMap.plan(p, "gpt-5.2", Effort.MAX).reasoningEffort)
        assertFalse(EffortMemory.isUnsupported(p, "gpt-5.2"))
    }

    // ---- end to end against a mock server ----
    private lateinit var server: MockWebServer
    @Before fun startServer() { server = MockWebServer(); server.start() }
    @After fun stopServer() { server.shutdown() }

    private fun sse(vararg events: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(events.joinToString("") { "data: $it\n\n" })

    @Test fun openAiClientRetriesWithoutReasoningEffortOn400() = runBlocking {
        val p = prov(ProviderType.OPENAI, "o3", base = server.url("/v1").toString())
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Unsupported parameter: 'reasoning_effort' is not supported with this model."}}"""))
        server.enqueue(sse("""{"choices":[{"delta":{"content":"hi"}}]}""", """{"choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":3,"completion_tokens":2,"total_tokens":5}}""", "[DONE]"))
        val r = OpenAiCompatClient(p).complete(LlmRequest("o3", "", listOf(LlmMessage("user", "x")), effort = Effort.HIGH)) {}
        assertEquals("hi", r.text)
        val first = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val second = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("high", first["reasoning_effort"]!!.jsonPrimitive.content)
        assertNull(second["reasoning_effort"])
        assertTrue(EffortMemory.isUnsupported(p, "o3"))
    }

    @Test fun anthropicClientRetriesWithoutThinkingOn400AndKeepsThinkingBlocks() = runBlocking {
        val p = prov(ProviderType.ANTHROPIC, "claude-sonnet-4-5", base = server.url("/v1").toString())
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"type":"error","error":{"type":"invalid_request_error","message":"thinking: Extra inputs are not permitted"}}"""))
        server.enqueue(sse(
            """{"type":"message_start","message":{"usage":{"input_tokens":5,"output_tokens":1}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"let me see"}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"SIG"}}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"tu1","name":"read_file","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"path\":\"a\"}"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":42}}"""))
        val r = AnthropicClient(p).complete(LlmRequest(p.model, "", listOf(LlmMessage("user", "x")), effort = Effort.HIGH)) {}
        val first = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val second = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertNotNull(first["thinking"]); assertNull(second["thinking"])
        assertEquals(1, r.toolCalls.size); assertEquals(42L, r.outputTokens)
        val blocks = Json.parseToJsonElement(r.toolCalls[0].thinking!!).jsonArray
        assertEquals("let me see", blocks[0].jsonObject["thinking"]!!.jsonPrimitive.content)
        assertEquals("SIG", blocks[0].jsonObject["signature"]!!.jsonPrimitive.content)
    }
}
