package com.pocketagent.app.index

import com.pocketagent.app.data.AppJson
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.ln
import kotlin.math.sqrt

@Serializable
data class Chunk(val path: String, val start: Int, val end: Int, val text: String, val vec: String? = null)

@Serializable
data class FileStamp(val path: String, val mtime: Long, val size: Long)

@Serializable
data class IndexData(val version: Int = 1, val embedModel: String? = null, val files: List<FileStamp> = emptyList(), val chunks: List<Chunk> = emptyList())

data class SearchHit(val path: String, val start: Int, val end: Int, val score: Double, val text: String)

typealias Embedder = suspend (List<String>) -> List<FloatArray>

/**
 * Local codebase index: line chunks of text files, BM25 keyword ranking always, plus embeddings
 * (cosine, hybrid with BM25) when an embeddings model is configured. Incremental: only files whose
 * mtime/size changed are re-chunked / re-embedded.
 */
class CodeIndex(private val root: File, private val store: File, private val embedModel: String? = null, private val embedder: Embedder? = null) {
    private val mutex = Mutex()
    private var data: IndexData? = null
    var lastError: String? = null; private set

    companion object {
        const val CHUNK_LINES = 40
        const val OVERLAP = 8
        private val skipDirs = setOf(".git", "build", ".gradle", "node_modules", ".idea", "__pycache__", "target", "dist", ".venv", "venv", ".pocketagent", ".next", "out")
        private val textExt = setOf("kt", "kts", "java", "js", "jsx", "ts", "tsx", "mjs", "cjs", "py", "go", "rs", "c", "h", "cc", "cpp", "hpp", "cs", "swift", "m", "rb", "php",
            "dart", "scala", "lua", "sh", "bash", "zsh", "sql", "html", "htm", "css", "scss", "less", "vue", "svelte", "xml", "json", "yaml", "yml", "toml", "gradle", "md", "mdx",
            "txt", "rst", "properties", "cfg", "ini", "env", "dockerfile", "makefile", "cmake", "proto", "graphql", "gql", "tf", "r", "jl", "ex", "exs", "erl", "hs", "clj", "elm", "pro")
        private const val MAX_FILE = 300_000L
        private const val MAX_FILES = 3000

        fun tokenize(s: String): List<String> {
            val out = ArrayList<String>()
            Regex("[A-Za-z_][A-Za-z0-9_]*|\\d+|[\\u0600-\\u06FF]+").findAll(s).forEach { m ->
                val w = m.value
                out += w.lowercase()
                // split camelCase / snake_case into parts too
                val parts = w.split('_').flatMap { it.split(Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")) }.filter { it.length > 1 }
                if (parts.size > 1) parts.forEach { out += it.lowercase() }
            }
            return out
        }

        fun chunkText(path: String, text: String): List<Chunk> {
            val lines = text.lines()
            if (lines.isEmpty()) return emptyList()
            val out = mutableListOf<Chunk>()
            var s = 0
            while (s < lines.size) {
                val e = minOf(lines.size, s + CHUNK_LINES)
                val body = lines.subList(s, e).joinToString("\n")
                if (body.isNotBlank()) out += Chunk(path, s + 1, e, body.take(6000))
                if (e >= lines.size) break
                s = e - OVERLAP
            }
            return out
        }

        fun encodeVec(v: FloatArray): String {
            val bb = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            v.forEach { bb.putFloat(it) }
            return Base64.getEncoder().encodeToString(bb.array())
        }

        fun decodeVec(s: String): FloatArray {
            val bb = ByteBuffer.wrap(Base64.getDecoder().decode(s)).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(bb.remaining() / 4) { bb.getFloat() }
        }

        fun cosine(a: FloatArray, b: FloatArray): Double {
            if (a.size != b.size || a.isEmpty()) return 0.0
            var d = 0.0; var na = 0.0; var nb = 0.0
            for (i in a.indices) { d += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
            return if (na == 0.0 || nb == 0.0) 0.0 else d / (sqrt(na) * sqrt(nb))
        }

        fun isIndexable(f: File): Boolean {
            if (!f.isFile || f.length() > MAX_FILE || f.length() == 0L) return false
            val ext = f.extension.lowercase().ifEmpty { f.name.lowercase() }
            return ext in textExt
        }
    }

    private fun load(): IndexData {
        data?.let { return it }
        val d = runCatching { AppJson.decodeFromString(IndexData.serializer(), store.readText()) }.getOrNull()
            ?.takeIf { it.embedModel == embedModel || embedModel == null } ?: IndexData(embedModel = embedModel)
        data = d
        return d
    }

    /** v1.3.4: no symlinks followed (SEC-12) and no credential files (.env, keys…) indexed or sent to an embedding API (SEC-16). */
    /** v1.4: also honours .gitignore / .cursorignore / .pocketagentignore (re-read on every update). */
    private fun scanFiles(): List<File> = com.pocketagent.app.util.IgnoreRules(root).files(root, skipDirs)
        .filter { isIndexable(it) && !com.pocketagent.app.util.SecretFiles.isSecret(it.name) }.take(MAX_FILES).toList()

    val stats: String get() = data?.let { "${it.files.size} files, ${it.chunks.size} chunks" + if (it.chunks.any { c -> c.vec != null }) ", embeddings: ${it.embedModel}" else ", keyword (BM25)" } ?: "not indexed"

    /** Brings the index up to date with the files on disk. Returns number of re-indexed files. */
    suspend fun update(onProgress: (String) -> Unit = {}): Int = mutex.withLock {
        val cur = load()
        val files = scanFiles()
        val stamps = files.associate { val r = it.relativeTo(root).invariantSeparatorsPath; r to FileStamp(r, it.lastModified(), it.length()) }
        val old = cur.files.associateBy { it.path }
        val changed = stamps.values.filter { old[it.path] != it }.map { it.path }.toSet()
        val removed = old.keys - stamps.keys
        if (changed.isEmpty() && removed.isEmpty() && (embedder == null || cur.chunks.all { it.vec != null })) return 0
        val kept = cur.chunks.filter { it.path !in changed && it.path !in removed }
        val fresh = changed.flatMap { p ->
            val t = runCatching { File(root, p).readText() }.getOrNull() ?: return@flatMap emptyList()
            if (t.take(4000).contains('\u0000')) emptyList() else chunkText(p, t)
        }
        var all = kept + fresh
        if (embedder != null) {
            val need = all.withIndex().filter { it.value.vec == null }
            val vecs = arrayOfNulls<String>(all.size)
            try {
                need.chunked(48).forEachIndexed { bi, batch ->
                    currentCoroutineContext().ensureActive()
                    onProgress("embedding ${minOf((bi + 1) * 48, need.size)}/${need.size}")
                    val res = embedder.invoke(batch.map { "${it.value.path}\n${it.value.text}".take(6000) })
                    batch.forEachIndexed { i, iv -> res.getOrNull(i)?.let { vecs[iv.index] = encodeVec(it) } }
                }
                lastError = null
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                lastError = "Embeddings failed, using keyword search: ${e.message}"
            }
            all = all.mapIndexed { i, c -> if (vecs[i] != null) c.copy(vec = vecs[i]) else c }
        }
        val nd = IndexData(1, embedModel, stamps.values.toList(), all)
        data = nd
        store.parentFile?.mkdirs()
        store.writeText(AppJson.encodeToString(IndexData.serializer(), nd))
        changed.size + removed.size
    }

    fun clear() { data = null; store.delete() }

    private fun bm25(query: String, chunks: List<Chunk>): DoubleArray {
        val q = tokenize(query).distinct()
        val docs = chunks.map { tokenize(it.path + " " + it.text) }
        val n = docs.size.toDouble()
        val avg = docs.sumOf { it.size }.toDouble() / maxOf(1.0, n)
        val df = HashMap<String, Int>()
        docs.forEach { d -> d.toSet().forEach { t -> if (t in q) df[t] = (df[t] ?: 0) + 1 } }
        val k1 = 1.2; val b = 0.75
        return DoubleArray(docs.size) { i ->
            val tf = HashMap<String, Int>(); docs[i].forEach { t -> if (t in q) tf[t] = (tf[t] ?: 0) + 1 }
            var s = 0.0
            for (t in q) {
                val f = tf[t] ?: continue
                val idf = ln(1 + (n - (df[t] ?: 0) + 0.5) / ((df[t] ?: 0) + 0.5))
                s += idf * (f * (k1 + 1)) / (f + k1 * (1 - b + b * docs[i].size / avg))
            }
            // path match bonus
            if (q.any { chunks[i].path.lowercase().contains(it) }) s *= 1.2
            s
        }
    }

    suspend fun search(query: String, k: Int = 8): List<SearchHit> {
        update()
        val d = mutex.withLock { load() }
        val chunks = d.chunks
        if (chunks.isEmpty()) return emptyList()
        val kw = bm25(query, chunks)
        val maxKw = kw.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val useVec = embedder != null && chunks.count { it.vec != null } > chunks.size / 2
        val scores = if (useVec) {
            val qv = try { embedder!!.invoke(listOf(query)).firstOrNull() } catch (e: Exception) { lastError = e.message; null }
            if (qv == null) kw.map { it / maxKw }.toDoubleArray()
            else DoubleArray(chunks.size) { i ->
                val cos = chunks[i].vec?.let { cosine(qv, decodeVec(it)) } ?: 0.0
                0.65 * cos + 0.35 * (kw[i] / maxKw)
            }
        } else kw.map { it / maxKw }.toDoubleArray()
        return scores.withIndex().filter { it.value > 0.0 }.sortedByDescending { it.value }.take(k)
            .map { (i, s) -> val c = chunks[i]; SearchHit(c.path, c.start, c.end, s, c.text) }
    }

    suspend fun searchText(query: String, k: Int = 8): String {
        val hits = search(query, k)
        if (hits.isEmpty()) return "No relevant code found for: $query"
        return buildString {
            lastError?.let { appendLine("(note: $it)") }
            hits.forEach { h ->
                appendLine("── ${h.path}:${h.start}-${h.end}  (score ${"%.3f".format(h.score)})")
                appendLine(h.text.take(2500)); appendLine()
            }
        }.take(24_000)
    }
}
