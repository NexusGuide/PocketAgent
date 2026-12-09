package com.pocketagent.app.llm

import com.pocketagent.app.data.AppJson
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/** OpenAI Chat Completions API (also used for Gemini, OpenRouter, DeepSeek, Groq, Ollama, LM Studio...). */
class OpenAiCompatClient(private val p: ProviderConfig) : LlmClient {
    private val base = p.baseUrl.trimEnd('/')

    private fun Request.Builder.auth(): Request.Builder {
        if (p.apiKey.isNotBlank()) header("Authorization", "Bearer ${p.apiKey}")
        if (p.type == ProviderType.OPENROUTER) {
            header("HTTP-Referer", "https://github.com/pocketagent")
            header("X-Title", "Pocket Agent")
        }
        return this
    }

    private fun buildBody(req: LlmRequest, includeUsage: Boolean): JsonObject = buildJsonObject {
        put("model", req.model)
        put("stream", true)
        if (includeUsage) putJsonObject("stream_options") { put("include_usage", true) }
        putJsonArray("messages") {
            if (req.system.isNotBlank()) addJsonObject { put("role", "system"); put("content", req.system) }
            for (m in req.messages) {
                when (m.role) {
                    "assistant" -> addJsonObject {
                        put("role", "assistant")
                        if (m.content.isNotEmpty() || m.toolCalls.isEmpty()) put("content", m.content) else put("content", JsonNull)
                        if (m.toolCalls.isNotEmpty()) putJsonArray("tool_calls") {
                            m.toolCalls.forEach { tc ->
                                addJsonObject {
                                    put("id", tc.id); put("type", "function")
                                    putJsonObject("function") { put("name", tc.name); put("arguments", tc.arguments.ifBlank { "{}" }) }
                                }
                            }
                        }
                    }
                    "tool" -> addJsonObject {
                        put("role", "tool"); put("tool_call_id", m.toolCallId ?: ""); put("content", m.content)
                    }
                    else -> addJsonObject {
                        put("role", "user")
                        if (m.images.isEmpty()) put("content", m.content)
                        else putJsonArray("content") {
                            addJsonObject { put("type", "text"); put("text", m.content.ifEmpty { "(image)" }) }
                            m.images.forEach { img ->
                                addJsonObject { put("type", "image_url"); putJsonObject("image_url") { put("url", "data:${img.mime};base64,${img.base64}") } }
                            }
                        }
                    }
                }
            }
        }
        if (req.tools.isNotEmpty()) {
            putJsonArray("tools") {
                req.tools.forEach { t ->
                    addJsonObject {
                        put("type", "function")
                        putJsonObject("function") { put("name", t.name); put("description", t.description); put("parameters", t.parameters) }
                    }
                }
            }
        }
    }

    override suspend fun complete(req: LlmRequest, onDelta: (String) -> Unit): LlmResult {
        return try {
            doComplete(req, onDelta, includeUsage = p.type != ProviderType.CUSTOM)
        } catch (e: LlmException) {
            // Some servers reject stream_options; retry once without it.
            if (e.message?.contains("stream_options") == true || (e.message?.startsWith("HTTP 400") == true && p.type != ProviderType.CUSTOM && e.message!!.contains("include_usage")))
                doComplete(req, onDelta, includeUsage = false)
            else throw e
        }
    }

    private class PartialCall(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())

    private suspend fun doComplete(req: LlmRequest, onDelta: (String) -> Unit, includeUsage: Boolean): LlmResult {
        val body = AppJson.encodeToString(JsonObject.serializer(), buildBody(req, includeUsage))
        val request = Request.Builder().url("$base/chat/completions").auth()
            .header("Accept", "text/event-stream")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        return Http.execute(request) { resp ->
            if (!resp.isSuccessful) throw LlmException(Http.errorText(resp))
            val text = StringBuilder()
            val calls = sortedMapOf<Int, PartialCall>()
            var inTok = 0L; var outTok = 0L; var finish: String? = null
            Http.readSse(resp) { _, data ->
                if (data == "[DONE]") return@readSse
                val obj = try { AppJson.parseToJsonElement(data).jsonObject } catch (e: Exception) { return@readSse }
                obj["error"]?.let { throw LlmException(it.toString().take(1000)) }
                (obj["usage"] as? JsonObject)?.let { u ->
                    u["prompt_tokens"]?.jsonPrimitive?.longOrNull?.let { inTok = it }
                    u["completion_tokens"]?.jsonPrimitive?.longOrNull?.let { outTok = it }
                }
                val choices = obj["choices"] as? JsonArray ?: return@readSse
                for (ch in choices) {
                    val c = ch.jsonObject
                    (c["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { finish = it }
                    val delta = c["delta"] as? JsonObject ?: c["message"] as? JsonObject ?: continue
                    (delta["content"] as? JsonPrimitive)?.contentOrNull?.let { if (it.isNotEmpty()) { text.append(it); onDelta(it) } }
                    (delta["tool_calls"] as? JsonArray)?.forEachIndexed { pos, tcEl ->
                        val tc = tcEl.jsonObject
                        val idx = tc["index"]?.jsonPrimitive?.intOrNull ?: pos
                        val pc = calls.getOrPut(idx) { PartialCall() }
                        (tc["id"] as? JsonPrimitive)?.contentOrNull?.let { if (it.isNotEmpty()) pc.id = it }
                        (tc["function"] as? JsonObject)?.let { f ->
                            (f["name"] as? JsonPrimitive)?.contentOrNull?.let { if (it.isNotEmpty()) pc.name = it }
                            (f["arguments"] as? JsonPrimitive)?.contentOrNull?.let { pc.args.append(it) }
                        }
                    }
                }
            }
            val toolCalls = calls.values.filter { it.name.isNotBlank() }.map {
                ToolCall(it.id.ifBlank { "call_" + UUID.randomUUID().toString().take(12) }, it.name, it.args.toString().ifBlank { "{}" })
            }
            LlmResult(text.toString(), toolCalls, inTok, outTok, finish)
        }
    }

    override suspend fun listModels(): List<String> {
        val request = Request.Builder().url("$base/models").auth().get().build()
        return Http.execute(request) { resp ->
            if (!resp.isSuccessful) throw LlmException(Http.errorText(resp))
            val obj = AppJson.parseToJsonElement(resp.body!!.string())
            val arr = (obj as? JsonObject)?.get("data") as? JsonArray ?: (obj as? JsonObject)?.get("models") as? JsonArray ?: (obj as? JsonArray) ?: JsonArray(emptyList())
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                (o["id"] ?: o["name"])?.jsonPrimitive?.contentOrNull?.removePrefix("models/")
            }.sorted()
        }
    }

    override suspend fun embed(model: String, inputs: List<String>): List<FloatArray> {
        val body = buildJsonObject { put("model", model); putJsonArray("input") { inputs.forEach { add(it) } } }
        val request = Request.Builder().url("$base/embeddings").auth()
            .post(AppJson.encodeToString(JsonObject.serializer(), body).toRequestBody("application/json".toMediaType())).build()
        return Http.execute(request) { resp ->
            if (!resp.isSuccessful) throw LlmException(Http.errorText(resp))
            val data = AppJson.parseToJsonElement(resp.body!!.string()).jsonObject["data"]?.jsonArray ?: throw LlmException("No embeddings in response")
            data.sortedBy { it.jsonObject["index"]?.jsonPrimitive?.intOrNull ?: 0 }.map { el ->
                val arr = el.jsonObject["embedding"]!!.jsonArray
                FloatArray(arr.size) { i -> arr[i].jsonPrimitive.float }
            }
        }
    }
}
