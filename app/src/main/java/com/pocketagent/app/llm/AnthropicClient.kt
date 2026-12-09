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
    private fun convert(messages: List<LlmMessage>): JsonArray {
        data class Turn(val role: String, val blocks: MutableList<JsonObject>)
        val turns = mutableListOf<Turn>()
        fun add(role: String, block: JsonObject) {
            if (turns.isNotEmpty() && turns.last().role == role) turns.last().blocks.add(block)
            else turns.add(Turn(role, mutableListOf(block)))
        }
        for (m in messages) {
            when (m.role) {
                "assistant" -> {
                    if (m.content.isNotBlank()) add("assistant", buildJsonObject { put("type", "text"); put("text", m.content) })
                    m.toolCalls.forEach { tc ->
                        add("assistant", buildJsonObject { put("type", "tool_use"); put("id", tc.id); put("name", tc.name); put("input", parseArgs(tc.arguments)) })
                    }
                }
                "tool" -> add("user", buildJsonObject {
                    put("type", "tool_result"); put("tool_use_id", m.toolCallId ?: ""); put("content", m.content.ifEmpty { "(empty)" })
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

    private class Block(val type: String, val id: String = "", val name: String = "", val sb: StringBuilder = StringBuilder())

    override suspend fun complete(req: LlmRequest, onDelta: (String) -> Unit): LlmResult {
        val bodyObj = buildJsonObject {
            put("model", req.model)
            put("max_tokens", req.maxTokens)
            put("stream", true)
            if (req.system.isNotBlank()) put("system", req.system)
            put("messages", convert(req.messages))
            if (req.tools.isNotEmpty()) putJsonArray("tools") {
                req.tools.forEach { t -> addJsonObject { put("name", t.name); put("description", t.description); put("input_schema", t.parameters) } }
            }
        }
        val request = Request.Builder().url("$base/messages").auth()
            .header("Accept", "text/event-stream")
            .post(AppJson.encodeToString(JsonObject.serializer(), bodyObj).toRequestBody("application/json".toMediaType())).build()
        return Http.execute(request) { resp ->
            if (!resp.isSuccessful) throw LlmException(Http.errorText(resp))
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
                        val idx = o["index"]!!.jsonPrimitive.int
                        val cb = o["content_block"]!!.jsonObject
                        val type = cb["type"]!!.jsonPrimitive.content
                        blocks[idx] = Block(type, cb["id"]?.jsonPrimitive?.contentOrNull ?: "", cb["name"]?.jsonPrimitive?.contentOrNull ?: "")
                        if (type == "text") cb["text"]?.jsonPrimitive?.contentOrNull?.let { if (it.isNotEmpty()) { blocks[idx]!!.sb.append(it); onDelta(it) } }
                    }
                    "content_block_delta" -> {
                        val idx = o["index"]!!.jsonPrimitive.int
                        val d = o["delta"]!!.jsonObject
                        val b = blocks[idx] ?: return@readSse
                        when (d["type"]?.jsonPrimitive?.contentOrNull) {
                            "text_delta" -> d["text"]?.jsonPrimitive?.contentOrNull?.let { b.sb.append(it); onDelta(it) }
                            "input_json_delta" -> d["partial_json"]?.jsonPrimitive?.contentOrNull?.let { b.sb.append(it) }
                        }
                    }
                    "message_delta" -> {
                        o["delta"]?.jsonObject?.get("stop_reason")?.jsonPrimitive?.contentOrNull?.let { stop = it }
                        o["usage"]?.jsonObject?.get("output_tokens")?.jsonPrimitive?.longOrNull?.let { outTok = it }
                    }
                    "error" -> throw LlmException(o["error"].toString().take(1000))
                }
            }
            val text = blocks.values.filter { it.type == "text" }.joinToString("") { it.sb.toString() }
            val calls = blocks.values.filter { it.type == "tool_use" }.map { ToolCall(it.id, it.name, it.sb.toString().ifBlank { "{}" }) }
            LlmResult(text, calls, inTok, outTok, stop)
        }
    }

    override suspend fun listModels(): List<String> {
        val request = Request.Builder().url("$base/models?limit=100").auth().get().build()
        return Http.execute(request) { resp ->
            if (!resp.isSuccessful) throw LlmException(Http.errorText(resp))
            val arr = AppJson.parseToJsonElement(resp.body!!.string()).jsonObject["data"] as? JsonArray ?: JsonArray(emptyList())
            arr.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
        }
    }
}
