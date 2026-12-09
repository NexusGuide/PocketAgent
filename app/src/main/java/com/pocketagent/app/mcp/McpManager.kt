package com.pocketagent.app.mcp

import com.pocketagent.app.data.SecureStore
import com.pocketagent.app.llm.ToolSpec
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

data class McpRoute(val server: McpServerConfig, val tool: McpToolInfo)

/** Keeps one live client per enabled server and exposes their tools to the agent as server__tool. */
class McpManager(private val secure: SecureStore) {
    private val clients = ConcurrentHashMap<String, McpClient>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun lock(id: String) = locks.getOrPut(id) { Mutex() }

    suspend fun client(cfg: McpServerConfig): McpClient = lock(cfg.id).withLock {
        clients[cfg.id]?.let { return it }
        val c = McpClient(cfg)
        c.connect()
        clients[cfg.id] = c
        c
    }

    fun disconnect(id: String) { clients.remove(id)?.close() }

    /** Connects, lists tools, caches them in the (encrypted) config. */
    suspend fun refreshTools(cfg: McpServerConfig): McpServerConfig {
        disconnect(cfg.id)
        val tools = client(cfg).listTools()
        val updated = cfg.copy(cachedTools = tools)
        secure.saveMcp(updated)
        return updated
    }

    /** Tool specs for all enabled servers (uses cached tool lists; refreshes servers with an empty cache). */
    suspend fun agentTools(): Map<String, McpRoute> {
        val out = linkedMapOf<String, McpRoute>()
        for (s0 in secure.mcpServers.value.filter { it.enabled }) {
            val s = if (s0.cachedTools.isEmpty()) runCatching { refreshTools(s0) }.getOrElse { s0 } else s0
            s.cachedTools.forEach { t -> out[JsonRpc.namespaced(s.name, t.name)] = McpRoute(s, t) }
        }
        return out
    }

    fun specs(routes: Map<String, McpRoute>): List<ToolSpec> = routes.map { (n, r) ->
        val schema = if (r.tool.inputSchema["type"] == null) JsonObject(r.tool.inputSchema + ("type" to kotlinx.serialization.json.JsonPrimitive("object"))) else r.tool.inputSchema
        ToolSpec(n, "[MCP ${r.server.name}] ${r.tool.description}".take(1000), schema)
    }

    suspend fun call(route: McpRoute, args: JsonObject): Pair<String, Boolean> = try {
        client(route.server).callTool(route.tool.name, args)
    } catch (e: McpException) {
        // session may have expired: reconnect once
        disconnect(route.server.id)
        client(route.server).callTool(route.tool.name, args)
    }

    companion object {
        fun emptySchema() = buildJsonObject { put("type", "object") }
    }
}
