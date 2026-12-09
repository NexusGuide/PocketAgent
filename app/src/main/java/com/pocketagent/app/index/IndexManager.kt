package com.pocketagent.app.index

import android.content.Context
import com.pocketagent.app.data.SecureStore
import com.pocketagent.app.data.SettingsStore
import com.pocketagent.app.llm.LlmClients
import com.pocketagent.app.llm.ProviderType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** One CodeIndex per project; embeddings come from the provider/model chosen in Settings (else BM25 only). */
class IndexManager(private val context: Context, private val settings: SettingsStore, private val secure: SecureStore) {
    private val map = ConcurrentHashMap<String, CodeIndex>()
    val status = MutableStateFlow<Map<String, String>>(emptyMap())

    private fun embedKey(): String? {
        val s = settings.state.value
        val p = secure.provider(s.embedProvider.ifBlank { null }) ?: return null
        if (s.embedModel.isBlank() || p.type == ProviderType.ANTHROPIC) return null
        return p.id + "|" + s.embedModel
    }

    fun get(project: String, root: File): CodeIndex {
        val key = embedKey()
        val mapKey = "$project|${root.path}|$key"
        return map.getOrPut(mapKey) {
            map.keys.filter { it.startsWith("$project|") }.forEach { map.remove(it) }
            val s = settings.state.value
            val embedder: Embedder? = if (key != null) {
                val p = secure.provider(s.embedProvider)!!
                val model = s.embedModel
                val client = LlmClients.forProvider(p)
                val f: Embedder = { texts -> client.embed(model, texts) }
                f
            } else null
            CodeIndex(root, File(context.filesDir, "index/${project}.json"), key, embedder)
        }
    }

    suspend fun search(project: String, root: File, query: String, k: Int = 8): String {
        val idx = get(project, root)
        status.update { it + (project to "indexing…") }
        try { idx.update { p -> status.update { m -> m + (project to p) } } } finally { status.update { it + (project to idx.stats) } }
        return idx.searchText(query, k)
    }

    suspend fun reindex(project: String, root: File, full: Boolean): String {
        val idx = get(project, root)
        if (full) idx.clear()
        status.update { it + (project to "indexing…") }
        val n = try { idx.update { p -> status.update { m -> m + (project to p) } } } catch (e: Exception) {
            status.update { it + (project to "error: ${e.message}") }; throw e
        }
        val st = idx.stats + (idx.lastError?.let { " — $it" } ?: "")
        status.update { it + (project to st) }
        return "$n files updated · $st"
    }

    fun stats(project: String, root: File): String = status.value[project] ?: get(project, root).stats
}
