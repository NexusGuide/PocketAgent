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
    /** v1.3.4 (MCP-03): last refresh attempt per server with an empty tool list (no reconnect on every agent step). */
    private val lastEmptyRefresh = ConcurrentHashMap<String, Long>()

    private fun lock(id: String) = locks.getOrPut(id) { Mutex() }

    suspend fun client(cfg: McpServerConfig): McpClient = lock(cfg.id).withLock {
        clients[cfg.id]?.let { return it }
        val c = McpClient(cfg)
        c.connect()
        clients[cfg.id] = c
        c
    }

    fun disconnect(id: String, resetBackoff: Boolean = true) { clients.remove(id)?.close(); if (resetBackoff) lastEmptyRefresh.remove(id) }

    /** Connects, lists tools, caches them in the (encrypted) config. */
    suspend fun refreshTools(cfg: McpServerConfig): McpServerConfig {
        disconnect(cfg.id, resetBackoff = false)
        val tools = client(cfg).listTools()
        val updated = cfg.copy(cachedTools = tools)
        secure.saveMcp(updated)
        return updated
    }

    /** Tool specs for all enabled servers (uses cached tool lists; refreshes servers with an empty cache). */
    suspend fun agentTools(): Map<String, McpRoute> {
        val out = linkedMapOf<String, McpRoute>()
        val now = System.currentTimeMillis()
        for (s0 in secure.mcpServers.value.filter { it.enabled }) {
            val s = if (s0.cachedTools.isEmpty() && now - (lastEmptyRefresh[s0.id] ?: 0L) > EMPTY_RETRY_MS) {
                lastEmptyRefresh[s0.id] = now
                runCatching { refreshTools(s0) }.getOrElse { s0 }
            } else s0
            // v1.3.4 (MCP-02): names stay unique after truncation to 64 chars
            s.cachedTools.forEach { t -> out[com.pocketagent.app.util.McpNames.unique(JsonRpc.namespaced(s.name, t.name), out.keys)] = McpRoute(s, t) }
        }
        return out
    }

    fun specs(routes: Map<String, McpRoute>): List<ToolSpec> = routes.map { (n, r) ->
        val schema = com.pocketagent.app.util.McpNames.sanitizeSchema(r.tool.inputSchema)
        ToolSpec(n, "[MCP ${r.server.name}] ${r.tool.description}".take(1000), schema)
    }

    suspend fun call(route: McpRoute, args: JsonObject): Pair<String, Boolean> = try {
        client(route.server).callTool(route.tool.name, args)
    } catch (e: McpSessionExpired) {
        // v1.3.4 (MCP-06): only an expired session is retried (any other error may come after the tool already ran)
        disconnect(route.server.id)
        client(route.server).callTool(route.tool.name, args)
    }

    companion object {
        fun emptySchema() = buildJsonObject { put("type", "object") }
        const val EMPTY_RETRY_MS = 5 * 60_000L
    }
}
