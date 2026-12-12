package com.pocketagent.app.mcp

import com.pocketagent.app.data.AppJson
import com.pocketagent.app.llm.Http
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@Serializable
data class McpToolInfo(val name: String, val description: String = "", val inputSchema: JsonObject = buildJsonObject { put("type", "object") })

@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val transport: String = "http",          // http (Streamable HTTP) | sse (legacy HTTP+SSE)
    val authHeader: String = "Authorization",
    val authValue: String = "",              // e.g. "Bearer xxx" — stored encrypted with the rest of the config
    val enabled: Boolean = true,
    val approvalDefault: Boolean = true,     // tools require approval unless overridden
    val toolApproval: Map<String, Boolean> = emptyMap(),
    val cachedTools: List<McpToolInfo> = emptyList(),
) {
    fun requiresApproval(tool: String) = toolApproval[tool] ?: approvalDefault
}

data class McpPreset(val name: String, val url: String, val transport: String, val authHint: String)

object McpPresets {
    val all = listOf(
        McpPreset("GitHub", "https://api.githubcopilot.com/mcp/", "http", "Bearer <GitHub token>"),
        McpPreset("Context7 (docs)", "https://mcp.context7.com/mcp", "http", ""),
        McpPreset("DeepWiki", "https://mcp.deepwiki.com/mcp", "http", ""),
        McpPreset("DeepWiki (SSE)", "https://mcp.deepwiki.com/sse", "sse", ""),
        McpPreset("Custom URL", "https://", "http", ""),
    )
}

open class McpException(msg: String) : Exception(msg)
/** v1.3.4 (MCP-06): the only error after which a call is retried (the server forgot the session; the tool did not run). */
class McpSessionExpired(msg: String) : McpException(msg)

/** JSON-RPC 2.0 message building/parsing for MCP (pure, unit-tested). */
object JsonRpc {
    const val PROTOCOL_VERSION = "2025-06-18"

    fun request(id: Long, method: String, params: JsonObject? = null): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id); put("method", method)
        if (params != null) put("params", params)
    }

    fun notification(method: String, params: JsonObject? = null): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0"); put("method", method)
        if (params != null) put("params", params)
    }

    fun initializeParams(clientName: String = "PocketAgent", version: String = "1.0") = buildJsonObject {
        put("protocolVersion", PROTOCOL_VERSION)
        putJsonObject("capabilities") { }
        putJsonObject("clientInfo") { put("name", clientName); put("version", version) }
    }

    fun idOf(msg: JsonObject): Long? = (msg["id"] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }

    /** Returns the `result` of a response or throws on `error`. */
    fun resultOf(msg: JsonObject): JsonObject {
        (msg["error"] as? JsonObject)?.let { e ->
            throw McpException("MCP error ${e["code"]?.jsonPrimitive?.contentOrNull ?: ""}: ${e["message"]?.jsonPrimitive?.contentOrNull ?: e.toString()}")
        }
        return msg["result"] as? JsonObject ?: buildJsonObject { }
    }

    /** Finds the response with [id] in a JSON body (object or batch array). */
    fun findInJson(body: String, id: Long): JsonObject? = when (val el = AppJson.parseToJsonElement(body)) {
        is JsonObject -> el.takeIf { idOf(it) == id || it["id"] == null && it["error"] != null }
        is JsonArray -> el.mapNotNull { it as? JsonObject }.firstOrNull { idOf(it) == id }
        else -> null
    }

    /** Parses an SSE body (text/event-stream) and returns the message with [id]. */
    fun findInSse(body: String, id: Long): JsonObject? {
        val data = StringBuilder()
        fun flush(): JsonObject? {
            if (data.isEmpty()) return null
            val s = data.toString(); data.setLength(0)
            return try { findInJson(s, id) } catch (e: Exception) { null }
        }
        for (line in body.lines()) {
            when {
                line.isEmpty() -> flush()?.let { return it }
                line.startsWith("data:") -> { if (data.isNotEmpty()) data.append('\n'); data.append(line.substring(5).trimStart()) }
            }
        }
        return flush()
    }

    fun parseTools(result: JsonObject): List<McpToolInfo> = (result["tools"] as? JsonArray ?: JsonArray(emptyList())).mapNotNull { el ->
        val o = el as? JsonObject ?: return@mapNotNull null
        val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        McpToolInfo(name, o["description"]?.jsonPrimitive?.contentOrNull ?: "",
            (o["inputSchema"] as? JsonObject) ?: buildJsonObject { put("type", "object") })
    }

    /** Converts a tools/call result into text for the model. Returns (text, isError). */
    fun callResultText(result: JsonObject): Pair<String, Boolean> {
        val isError = (result["isError"] as? JsonPrimitive)?.booleanOrNull == true
        val parts = (result["content"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            when (o["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> o["text"]?.jsonPrimitive?.contentOrNull
                "image" -> "[image ${o["mimeType"]?.jsonPrimitive?.contentOrNull ?: ""}]"
                "resource" -> (o["resource"] as? JsonObject)?.let { r -> r["text"]?.jsonPrimitive?.contentOrNull ?: "[resource ${r["uri"]?.jsonPrimitive?.contentOrNull}]" }
                "resource_link" -> "[resource ${o["uri"]?.jsonPrimitive?.contentOrNull}]"
                else -> o.toString()
            }
        } ?: emptyList()
        val structured = result["structuredContent"]?.let { "\n" + it.toString() } ?: ""
        val text = (parts.joinToString("\n") + if (parts.isEmpty()) structured else "").ifBlank { "(empty result)" }
        return text to isError
    }

    /** Agent-facing tool name: server__tool, restricted to [a-zA-Z0-9_-], max 64 chars. */
    fun namespaced(server: String, tool: String): String {
        val s = server.replace(Regex("[^A-Za-z0-9_-]"), "_").trim('_').ifEmpty { "mcp" }.take(20)
        val t = tool.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return "${s}__$t".take(64)
    }
}

/** MCP client over Streamable HTTP or legacy HTTP+SSE. */
class McpClient(private val cfg: McpServerConfig, baseClient: OkHttpClient = Http.client) {
    private val client = baseClient.newBuilder().readTimeout(120, TimeUnit.SECONDS).build()
    private val streamClient = baseClient.newBuilder().readTimeout(0, TimeUnit.SECONDS).build()
    private val ids = AtomicLong(1)
    private val json = "application/json".toMediaType()
    @Volatile var sessionId: String? = null; private set
    @Volatile var initialized = false; private set
    var serverInfo: String = ""; private set

    // legacy SSE transport state
    private var sseScope: CoroutineScope? = null
    private var sseCall: Call? = null
    @Volatile private var postEndpoint: String? = null
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()

    private fun Request.Builder.common(): Request.Builder {
        if (cfg.authValue.isNotBlank()) header(cfg.authHeader.ifBlank { "Authorization" }, cfg.authValue)
        sessionId?.let { header("Mcp-Session-Id", it) }
        if (initialized) header("MCP-Protocol-Version", JsonRpc.PROTOCOL_VERSION)
        return this
    }

    suspend fun connect() {
        if (initialized) return
        if (cfg.transport == "sse") openSse()
        val res = rpc("initialize", JsonRpc.initializeParams())
        serverInfo = (res["serverInfo"] as? JsonObject)?.let { "${it["name"]?.jsonPrimitive?.contentOrNull} ${it["version"]?.jsonPrimitive?.contentOrNull ?: ""}" } ?: ""
        initialized = true
        notify("notifications/initialized")
    }

    suspend fun listTools(): List<McpToolInfo> {
        connect()
        val out = mutableListOf<McpToolInfo>()
        var cursor: String? = null
        repeat(10) {
            val res = rpc("tools/list", cursor?.let { c -> buildJsonObject { put("cursor", c) } })
            out += JsonRpc.parseTools(res)
            cursor = res["nextCursor"]?.jsonPrimitive?.contentOrNull
            if (cursor == null) return out
        }
        return out
    }

    suspend fun callTool(name: String, args: JsonObject): Pair<String, Boolean> {
        connect()
        val res = rpc("tools/call", buildJsonObject { put("name", name); put("arguments", args) })
        return JsonRpc.callResultText(res)
    }

    private suspend fun notify(method: String) {
        val body = AppJson.encodeToString(JsonObject.serializer(), JsonRpc.notification(method))
        val url = if (cfg.transport == "sse") postEndpoint ?: return else cfg.url
        try {
            Http.executeWith(client, Request.Builder().url(url).common().header("Accept", "application/json, text/event-stream").post(body.toRequestBody(json)).build()) { }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    private suspend fun rpc(method: String, params: JsonObject?): JsonObject {
        val id = ids.getAndIncrement()
        val msg = JsonRpc.request(id, method, params)
        val body = AppJson.encodeToString(JsonObject.serializer(), msg)
        if (cfg.transport == "sse") {
            val d = CompletableDeferred<JsonObject>()
            pending[id] = d
            try {
                val ep = postEndpoint ?: throw McpException("SSE endpoint not received")
                Http.executeWith(client, Request.Builder().url(ep).common().post(body.toRequestBody(json)).build()) { r ->
                    if (!r.isSuccessful) throw McpException(Http.errorText(r))
                    // Some servers answer directly in the POST body.
                    val ct = r.header("Content-Type") ?: ""
                    val txt = Http.readLimited(r).first
                    if (txt.isNotBlank() && ct.contains("json")) JsonRpc.findInJson(txt, id)?.let { d.complete(it) }
                }
                return JsonRpc.resultOf(withTimeout(120_000) { d.await() })
            } finally { pending.remove(id) }
        }
        val req = Request.Builder().url(cfg.url).common()
            .header("Accept", "application/json, text/event-stream")
            .post(body.toRequestBody(json)).build()
        val resp = Http.executeWith(client, req) { r -> handleHttpResponse(r, id) }
        return JsonRpc.resultOf(resp)
    }

    private suspend fun handleHttpResponse(r: Response, id: Long): JsonObject {
        r.header("Mcp-Session-Id")?.let { sessionId = it }
        if (r.code == 404 && sessionId != null) { sessionId = null; initialized = false; throw McpSessionExpired("MCP session expired; retry") }
        if (!r.isSuccessful) throw McpException(Http.errorText(r))
        val ct = r.header("Content-Type") ?: ""
        if (ct.contains("text/event-stream")) {
            var found: JsonObject? = null
            // v1.3.4 (MCP-01): stop at the answer instead of waiting for the server to close the stream
            Http.readSseUntil(r) { _, data ->
                if (found == null) try { JsonRpc.findInJson(data, id)?.let { found = it } } catch (_: Exception) {}
                found != null
            }
            return found ?: throw McpException("No response for request $id in SSE stream")
        }
        val txt = Http.readLimited(r).first
        return JsonRpc.findInJson(txt, id) ?: throw McpException("No response for request $id: ${txt.take(300)}")
    }

    private suspend fun openSse() {
        if (sseScope != null) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.pocketagent.app.util.AppErrors.handler)
        sseScope = scope
        val endpoint = CompletableDeferred<String>()
        scope.launch {
            val call = streamClient.newCall(Request.Builder().url(cfg.url).common().header("Accept", "text/event-stream").get().build())
            sseCall = call
            try {
                call.execute().use { r ->
                    if (!r.isSuccessful) { endpoint.completeExceptionally(McpException(Http.errorText(r))); return@use }
                    Http.readSse(r) { event, data ->
                        if (event == "endpoint") {
                            val u = cfg.url.toHttpUrl().resolve(data.trim())?.toString() ?: data.trim()
                            // v1.3.4 (SEC-15): the auth header goes with every POST, so the endpoint must be the server itself
                            if (com.pocketagent.app.util.TokenPolicy.sameOrigin(cfg.url, u)) endpoint.complete(u)
                            else endpoint.completeExceptionally(McpException("MCP server sent an endpoint on another host ($u); refused so the auth token is not sent there"))
                        } else {
                            try {
                                val el = AppJson.parseToJsonElement(data)
                                val msgs = if (el is JsonArray) el.mapNotNull { it as? JsonObject } else listOfNotNull(el as? JsonObject)
                                msgs.forEach { m -> JsonRpc.idOf(m)?.let { pending[it]?.complete(m) } }
                            } catch (_: Exception) {}
                        }
                    }
                }
            } catch (e: Exception) {
                endpoint.completeExceptionally(e)
                pending.values.forEach { it.completeExceptionally(McpException("SSE stream closed: ${e.message}")) }
            }
        }
        postEndpoint = withTimeout(30_000) { endpoint.await() }
    }

    fun close() {
        sseCall?.cancel(); sseScope?.cancel(); sseScope = null; postEndpoint = null
        if (sessionId != null && cfg.transport != "sse") {
            // best-effort session termination
            try { client.newCall(Request.Builder().url(cfg.url).common().delete().build()).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: Call, e: java.io.IOException) {}
                override fun onResponse(call: Call, response: Response) { response.close() }
            }) } catch (_: Exception) {}
        }
        initialized = false; sessionId = null
    }
}
