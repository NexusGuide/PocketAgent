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

    /** v1.3: [plan] carries the effort parameters (EffortMap); [echoReasoning] sends DeepSeek reasoning_content back within the open turn. */
    internal fun buildBody(req: LlmRequest, includeUsage: Boolean, plan: EffortPlan = EffortPlan.NONE, echoReasoning: Boolean = true): JsonObject = buildJsonObject {
        val model = plan.modelOverride ?: req.model
        put("model", model)
        put("stream", true)
        EffortMap.applyOpenAi(plan, this)
        // DeepSeek thinking mode with tools: the reasoning of the current turn's tool sub-turns goes back (earlier turns are dropped)
        val lastUser = req.messages.indexOfLast { it.role == "user" }
        val echo = echoReasoning && p.type == ProviderType.DEEPSEEK && "reasoner" in model.lowercase()
        if (includeUsage) putJsonObject("stream_options") { put("include_usage", true) }
        putJsonArray("messages") {
            if (req.system.isNotBlank()) addJsonObject { put("role", "system"); put("content", req.system) }
            for ((mi, m) in req.messages.withIndex()) {
                when (m.role) {
                    "assistant" -> addJsonObject {
                        put("role", "assistant")
                        if (echo && mi > lastUser) m.toolCalls.firstOrNull()?.thinking?.let { put("reasoning_content", it) }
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

    override suspend fun complete(req: LlmRequest, onDelta: (String) -> Unit): LlmResult =
        EffortMap.withFallback(p, req.model, req.effort) { plan -> completeWith(req, plan, onDelta) }

    private suspend fun completeWith(req: LlmRequest, plan: EffortPlan, onDelta: (String) -> Unit): LlmResult {
        var echo = true
        var usage = p.type != ProviderType.CUSTOM
        var retried = 0
        while (true) {
            try {
                return doComplete(req, onDelta, usage, plan, echo)
            } catch (e: LlmException) {
                val msg = e.message ?: ""
                if (retried++ >= 2) throw e
                // Some servers reject stream_options; retry without it.
                if (usage && (msg.contains("stream_options") || (msg.startsWith("HTTP 400") && p.type != ProviderType.CUSTOM && msg.contains("include_usage")))) { usage = false; continue }
                // v1.3: a DeepSeek model that does not take reasoning_content back
                if (echo && p.type == ProviderType.DEEPSEEK && msg.contains("reasoning_content")) { echo = false; continue }
                throw e
            }
        }
    }

    private class PartialCall(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())

    private suspend fun doComplete(req: LlmRequest, onDelta: (String) -> Unit, includeUsage: Boolean, plan: EffortPlan, echo: Boolean): LlmResult {
        val body = AppJson.encodeToString(JsonObject.serializer(), buildBody(req, includeUsage, plan, echo))
        val request = Request.Builder().url("$base/chat/completions").auth()
            .header("Accept", "text/event-stream")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        return Http.execute(request) { resp ->
            if (!resp.isSuccessful) throw Http.httpError(resp)
            val text = StringBuilder()
            val calls = sortedMapOf<Int, PartialCall>()
            var inTok = 0L; var outTok = 0L; var reasonTok = 0L; var finish: String? = null
            val reasoning = StringBuilder()
            Http.readSse(resp) { _, data ->
                if (data == "[DONE]") return@readSse
                val obj = try { AppJson.parseToJsonElement(data).jsonObject } catch (e: Exception) { return@readSse }
                obj["error"]?.let { throw LlmException(it.toString().take(1000)) }
                (obj["usage"] as? JsonObject)?.let { u -> LlmUsage.read(u)?.let { (i, o, r) -> inTok = i; outTok = o; reasonTok = r } }
                val choices = obj["choices"] as? JsonArray ?: return@readSse
                for (ch in choices) {
                    val c = ch.jsonObject
                    (c["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { finish = it }
                    val delta = c["delta"] as? JsonObject ?: c["message"] as? JsonObject ?: continue
                    (delta["content"] as? JsonPrimitive)?.contentOrNull?.let { if (it.isNotEmpty()) { text.append(it); onDelta(it) } }
                    if (p.type == ProviderType.DEEPSEEK) (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull?.let { reasoning.append(it) }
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
            val toolCalls = calls.values.filter { it.name.isNotBlank() }.mapIndexed { i, it ->
                ToolCall(it.id.ifBlank { "call_" + UUID.randomUUID().toString().take(12) }, it.name, it.args.toString().ifBlank { "{}" },
                    thinking = if (i == 0 && reasoning.isNotEmpty()) reasoning.toString() else null)
            }
            LlmResult(text.toString(), toolCalls, inTok, outTok, finish, reasonTok)
        }
    }

    override suspend fun listModels(): List<String> {
        val request = Request.Builder().url("$base/models").auth().get().build()
        return Http.execute(request) { resp ->
            if (!resp.isSuccessful) throw Http.httpError(resp)
            val obj = AppJson.parseToJsonElement(resp.body!!.string())
            // v1.3.1: OpenRouter-style supported_parameters → which models take reasoning (cached with the model list)
            EffortMap.parseCaps(obj).takeIf { it.isNotEmpty() }?.let { EffortMemory.setCaps(p, it) }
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
            if (!resp.isSuccessful) throw Http.httpError(resp)
            val data = AppJson.parseToJsonElement(resp.body!!.string()).jsonObject["data"]?.jsonArray ?: throw LlmException("No embeddings in response")
            data.sortedBy { it.jsonObject["index"]?.jsonPrimitive?.intOrNull ?: 0 }.map { el ->
                val arr = el.jsonObject["embedding"]!!.jsonArray
                FloatArray(arr.size) { i -> arr[i].jsonPrimitive.float }
            }
        }
    }
}

/** v1.3: token usage of an OpenAI-compatible response, counting reasoning tokens as output. */
object LlmUsage {
    /** (input, output, reasoning) from a `usage` object; output is never less than total − prompt (Gemini reports thoughts only in the total). */
    fun read(u: JsonObject): Triple<Long, Long, Long>? {
        val inp = (u["prompt_tokens"] as? JsonPrimitive)?.longOrNull
        val comp = (u["completion_tokens"] as? JsonPrimitive)?.longOrNull
        if (inp == null && comp == null) return null
        val total = (u["total_tokens"] as? JsonPrimitive)?.longOrNull
        val reasoning = ((u["completion_tokens_details"] as? JsonObject)?.get("reasoning_tokens") as? JsonPrimitive)?.longOrNull ?: 0L
        val i = inp ?: 0L
        val out = maxOf(comp ?: 0L, if (total != null) total - i else 0L)
        return Triple(i, out, reasoning)
    }
}
