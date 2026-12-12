package com.pocketagent.app.llm

import com.pocketagent.app.data.AppJson
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Anthropic native Messages API with streaming + tool use. */
class AnthropicClient(private val p: ProviderConfig) : LlmClient {
    private val base = p.baseUrl.trimEnd('/')

    private fun Request.Builder.auth() = header("x-api-key", p.apiKey)
        .header("anthropic-version", "2023-06-01")

    private fun parseArgs(s: String): JsonElement = try {
        AppJson.parseToJsonElement(s.ifBlank { "{}" }).let { if (it is JsonObject) it else buildJsonObject { } }
    } catch (e: Exception) { buildJsonObject { } }

    /** Converts generic messages into alternating Anthropic messages with content blocks. */
    private fun convert(messages: List<LlmMessage>, withThinking: Boolean = false): JsonArray {
        data class Turn(val role: String, val blocks: MutableList<JsonObject>)
        val turns = mutableListOf<Turn>()
        fun add(role: String, block: JsonObject) {
            if (turns.isNotEmpty() && turns.last().role == role) turns.last().blocks.add(block)
            else turns.add(Turn(role, mutableListOf(block)))
        }
        for (m in messages) {
            when (m.role) {
                "assistant" -> {
                    // v1.3: with extended thinking on, the turn's thinking blocks go back first (required before tool_use)
                    if (withThinking) thinkingBlocks(m)?.forEach { add("assistant", it) }
                    if (m.content.isNotBlank()) add("assistant", buildJsonObject { put("type", "text"); put("text", m.content) })
                    m.toolCalls.forEach { tc ->
                        add("assistant", buildJsonObject { put("type", "tool_use"); put("id", tc.id); put("name", tc.name); put("input", parseArgs(tc.arguments)) })
                    }
                }
                "tool" -> add("user", buildJsonObject {
                    put("type", "tool_result"); put("tool_use_id", m.toolCallId ?: ""); put("content", m.content.ifEmpty { "(empty)" })
                    if (m.isError) put("is_error", true)
                })
                else -> {
                    m.images.forEach { img ->
                        add("user", buildJsonObject {
                            put("type", "image")
                            putJsonObject("source") { put("type", "base64"); put("media_type", img.mime); put("data", img.base64) }
                        })
                    }
                    add("user", buildJsonObject { put("type", "text"); put("text", m.content.ifEmpty { "." }) })
                }
            }
        }
        // first message must be user
        if (turns.isNotEmpty() && turns.first().role != "user") turns.add(0, Turn("user", mutableListOf(buildJsonObject { put("type", "text"); put("text", "(continue)") })))
        return buildJsonArray {
            turns.forEach { t -> addJsonObject { put("role", t.role); put("content", JsonArray(t.blocks)) } }
        }
    }

    private class Block(val type: String, val id: String = "", val name: String = "", val sb: StringBuilder = StringBuilder()) {
        var signature = ""; var data = ""
    }

    override suspend fun complete(req: LlmRequest, onDelta: (String) -> Unit): LlmResult =
        EffortMap.withFallback(p, req.model, req.effort) { plan -> doComplete(req, plan, onDelta) }

    /** v1.3: the request body (exposed for EffortTest). Thinking is only enabled when the open tool turn carries its thinking blocks. */
    internal fun buildBody(req: LlmRequest, plan: EffortPlan): JsonObject {
        val budget = plan.anthropicBudget?.takeIf { canThink(req.messages) }
        val level = plan.anthropicEffort
        return buildJsonObject {
            put("model", req.model)
            if (level != null) {
                // v1.3.1: newer models (4.6+, 5.x, Fable, Mythos): effort + adaptive thinking (a turn may legitimately have no thinking blocks)
                put("max_tokens", EffortMap.anthropicAdaptiveMaxTokens(req.model, level, req.maxTokens))
                putJsonObject("thinking") { put("type", "adaptive") }
                putJsonObject("output_config") { put("effort", level) }
            } else if (budget != null) {
                put("max_tokens", EffortMap.anthropicMaxTokens(req.model, budget, req.maxTokens))
                putJsonObject("thinking") { put("type", "enabled"); put("budget_tokens", budget) }   // no temperature with thinking
            } else put("max_tokens", req.maxTokens)
            put("stream", true)
            if (req.system.isNotBlank()) put("system", req.system)
            put("messages", convert(req.messages, withThinking = budget != null || level != null))
            if (req.tools.isNotEmpty()) putJsonArray("tools") {
                req.tools.forEach { t -> addJsonObject { put("name", t.name); put("description", t.description); put("input_schema", t.parameters) } }
            }
        }
    }

    private fun thinkingBlocks(m: LlmMessage): List<JsonObject>? = m.toolCalls.firstOrNull()?.thinking?.let { t ->
        runCatching { AppJson.parseToJsonElement(t).jsonArray.map { it.jsonObject } }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Anthropic rejects a thinking request whose open tool turn (last assistant message with tool calls, followed only by
     * tool results) has no thinking block — e.g. a turn made at Low effort or before v1.3. Such a step runs without thinking.
     */
    internal fun canThink(messages: List<LlmMessage>): Boolean {
        val i = messages.indexOfLast { it.role == "assistant" }
        if (i < 0) return true
        val last = messages[i]
        if (last.toolCalls.isEmpty() || messages.drop(i + 1).any { it.role != "tool" }) return true
        return thinkingBlocks(last) != null
    }

    private suspend fun doComplete(req: LlmRequest, plan: EffortPlan, onDelta: (String) -> Unit): LlmResult {
        val bodyObj = buildBody(req, plan)
        val request = Request.Builder().url("$base/messages").auth()
            .header("Accept", "text/event-stream")
            .post(AppJson.encodeToString(JsonObject.serializer(), bodyObj).toRequestBody("application/json".toMediaType())).build()
        return Http.execute(request) { resp ->
            if (!resp.isSuccessful) throw Http.httpError(resp)
            val blocks = sortedMapOf<Int, Block>()
            var inTok = 0L; var outTok = 0L; var stop: String? = null
            Http.readSse(resp) { _, data ->
                val o = try { AppJson.parseToJsonElement(data).jsonObject } catch (e: Exception) { return@readSse }
                when (o["type"]?.jsonPrimitive?.contentOrNull) {
                    "message_start" -> o["message"]?.jsonObject?.get("usage")?.jsonObject?.let { u ->
                        inTok = (u["input_tokens"]?.jsonPrimitive?.longOrNull ?: 0) +
                                (u["cache_read_input_tokens"]?.jsonPrimitive?.longOrNull ?: 0) +
                                (u["cache_creation_input_tokens"]?.jsonPrimitive?.longOrNull ?: 0)
                        outTok = u["output_tokens"]?.jsonPrimitive?.longOrNull ?: 0
                    }
                    "content_block_start" -> {
                        // v1.3.4 (LLM-01): a malformed / unknown block is skipped instead of crashing the stream
                        val idx = o["index"]?.jsonPrimitive?.intOrNull ?: return@readSse
                        val cb = o["content_block"] as? JsonObject ?: return@readSse
                        val type = cb["type"]?.jsonPrimitive?.contentOrNull ?: return@readSse
                        blocks[idx] = Block(type, cb["id"]?.jsonPrimitive?.contentOrNull ?: "", cb["name"]?.jsonPrimitive?.contentOrNull ?: "")
                        if (type == "redacted_thinking") blocks[idx]!!.data = cb["data"]?.jsonPrimitive?.contentOrNull ?: ""
                        if (type == "text") cb["text"]?.jsonPrimitive?.contentOrNull?.let { if (it.isNotEmpty()) { blocks[idx]!!.sb.append(it); onDelta(it) } }
                    }
                    "content_block_delta" -> {
                        val idx = o["index"]?.jsonPrimitive?.intOrNull ?: return@readSse
                        val d = o["delta"] as? JsonObject ?: return@readSse
                        val b = blocks[idx] ?: return@readSse
                        when (d["type"]?.jsonPrimitive?.contentOrNull) {
                            "text_delta" -> d["text"]?.jsonPrimitive?.contentOrNull?.let { b.sb.append(it); onDelta(it) }
                            "input_json_delta" -> d["partial_json"]?.jsonPrimitive?.contentOrNull?.let { b.sb.append(it) }
                            "thinking_delta" -> d["thinking"]?.jsonPrimitive?.contentOrNull?.let { b.sb.append(it) }
                            "signature_delta" -> d["signature"]?.jsonPrimitive?.contentOrNull?.let { b.signature += it }
                        }
                    }
                    "message_delta" -> {
                        o["delta"]?.jsonObject?.get("stop_reason")?.jsonPrimitive?.contentOrNull?.let { stop = it }
                        o["usage"]?.jsonObject?.get("output_tokens")?.jsonPrimitive?.longOrNull?.let { outTok = it }
                    }
                    "error" -> throw LlmErrors.fromStreamError(o["error"] ?: JsonNull)
                }
            }
            val text = blocks.values.filter { it.type == "text" }.joinToString("") { it.sb.toString() }
            var calls = blocks.values.filter { it.type == "tool_use" }.map { ToolCall(it.id, it.name, it.sb.toString().ifBlank { "{}" }) }
            val thinking = blocks.values.filter { it.type == "thinking" || it.type == "redacted_thinking" }
            if (thinking.isNotEmpty() && calls.isNotEmpty()) {
                val arr = buildJsonArray {
                    thinking.forEach { b ->
                        if (b.type == "thinking") addJsonObject { put("type", "thinking"); put("thinking", b.sb.toString()); put("signature", b.signature) }
                        else addJsonObject { put("type", "redacted_thinking"); put("data", b.data) }
                    }
                }
                calls = listOf(calls.first().copy(thinking = AppJson.encodeToString(JsonArray.serializer(), arr))) + calls.drop(1)
            }
            LlmResult(text, calls, inTok, outTok, stop)
        }
    }

    override suspend fun listModels(): List<String> {
        val request = Request.Builder().url("$base/models?limit=100").auth().get().build()
        return Http.execute(request) { resp ->
            if (!resp.isSuccessful) throw Http.httpError(resp)
            val root = AppJson.parseToJsonElement(resp.body!!.string())
            EffortMap.parseCaps(root).takeIf { it.isNotEmpty() }?.let { EffortMemory.setCaps(p, it) }
            val arr = root.jsonObject["data"] as? JsonArray ?: JsonArray(emptyList())
            arr.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
        }
    }
}
