package com.pocketagent.app.agent

import com.pocketagent.app.data.AppJson
import com.pocketagent.app.llm.Http
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File

// ---------------------------------------------------------------- front matter

/** Minimal YAML front matter (`---` key: value `---`) parser used by skills and .mdc rules. */
object FrontMatter {
    data class Doc(val meta: Map<String, String>, val body: String)

    fun parse(text: String): Doc {
        val t = text.removePrefix("\uFEFF")
        if (!t.startsWith("---")) return Doc(emptyMap(), t)
        val lines = t.lines()
        val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" } ?: return Doc(emptyMap(), t)
        val meta = linkedMapOf<String, String>()
        var lastKey: String? = null
        for (l in lines.subList(1, end)) {
            val m = Regex("^([A-Za-z0-9_-]+)\\s*:\\s*(.*)$").find(l)
            if (m != null) {
                lastKey = m.groupValues[1]
                meta[lastKey] = m.groupValues[2].trim().trim('"', '\'')
            } else if (lastKey != null && l.trim().startsWith("- ")) {
                // YAML list item → comma-joined
                val v = l.trim().removePrefix("- ").trim().trim('"', '\'')
                meta[lastKey] = listOf(meta[lastKey].orEmpty(), v).filter { it.isNotBlank() }.joinToString(",")
            }
        }
        return Doc(meta, lines.subList(end + 1, lines.size).joinToString("\n").trimStart('\n'))
    }

    fun render(meta: Map<String, String>, body: String) = buildString {
        appendLine("---"); meta.forEach { (k, v) -> appendLine("$k: $v") }; appendLine("---"); append(body)
    }
}

// ---------------------------------------------------------------- skills

data class Skill(val name: String, val description: String, val body: String, val source: String, val file: File? = null)

/** Skills: built-in, app-wide (filesDir/skills/<name>.md) and per project (.pocketagent/skills/<name>.md). */
class SkillRepo(private val appDir: File) {
    fun projectDir(root: File) = File(root, ".pocketagent/skills")

    private fun readDir(dir: File, source: String): List<Skill> = dir.listFiles { f -> f.isFile && f.name.endsWith(".md") }
        ?.sortedBy { it.name }?.mapNotNull { f -> runCatching { parse(f.readText(), f.nameWithoutExtension, source, f) }.getOrNull() } ?: emptyList()

    fun list(projectRoot: File?): List<Skill> {
        val all = linkedMapOf<String, Skill>()
        BuiltinSkills.all.forEach { all[it.name.lowercase()] = it }
        readDir(appDir, "app").forEach { all[it.name.lowercase()] = it }
        if (projectRoot != null) readDir(projectDir(projectRoot), "project").forEach { all[it.name.lowercase()] = it }
        return all.values.toList()
    }

    fun find(name: String, projectRoot: File?): Skill? {
        val n = name.trim().lowercase()
        val l = list(projectRoot)
        return l.firstOrNull { it.name.lowercase() == n } ?: l.firstOrNull { it.name.lowercase().contains(n) }
    }

    fun save(name: String, description: String, body: String, projectRoot: File?): File {
        val dir = if (projectRoot != null) projectDir(projectRoot) else appDir
        dir.mkdirs()
        val fname = name.trim().replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-').ifEmpty { "skill" } + ".md"
        val f = File(dir, fname)
        f.writeText(FrontMatter.render(linkedMapOf("name" to name.trim(), "description" to description.replace("\n", " ").trim()), body))
        return f
    }

    fun delete(skill: Skill) { skill.file?.delete() }

    companion object {
        fun parse(text: String, fallbackName: String, source: String, file: File? = null): Skill {
            val d = FrontMatter.parse(text)
            return Skill(d.meta["name"]?.ifBlank { null } ?: fallbackName, d.meta["description"] ?: d.body.lineSequence().firstOrNull { it.isNotBlank() }?.trim('#', ' ')?.take(120) ?: "",
                d.body, source, file)
        }
    }
}

object BuiltinSkills {
    val all = listOf(
        Skill("fix-github-issue", "Fix a GitHub issue end-to-end and open a Pull Request", """
# Fix a GitHub issue and open a PR
1. `github_read_issue` to read the issue and comments. Restate the problem in one sentence.
2. Explore: `codebase_search` / `search_code` / `read_file` to find the relevant code. Do not guess file contents.
3. `github_create_branch` named `fix/issue-<N>-<short-slug>`.
4. Make the smallest correct change with `edit_file` (read first). Add or update tests when the project has them.
5. If Termux is available, run the project's tests / build with `run_command` (or `run_diagnostics`) and fix failures.
6. `git_commit` with message `Fix #<N>: <summary>`.
7. `github_create_pr` with title `Fix #<N>: <summary>` and a body containing: what was wrong, what changed, how it was verified, and `Fixes #<N>`.
""".trimIndent(), "builtin"),
        Skill("write-tests", "Write unit tests for a file or feature using the project's existing test framework", """
# Write tests
1. Detect the test framework and conventions (look for test folders, build files, existing tests) before writing anything.
2. List the behaviours to cover: happy path, edge cases, error handling. Keep each test focused and named after the behaviour.
3. Put tests where the project already keeps them; mirror the source package/path.
4. Avoid network, time and randomness in tests; use fakes.
5. If Termux is available, run the tests with `run_command` and iterate until they pass. Otherwise explain how to run them.
""".trimIndent(), "builtin"),
        Skill("refactor", "Safely refactor code without changing behaviour", """
# Refactor safely
1. Identify the exact scope and the public API that must not change. Find all call sites with `search_code`.
2. Make small, mechanical steps (rename, extract, inline, move) with `edit_file`; keep each step compiling.
3. Do not mix behaviour changes into a refactor. Note any bugs you find instead of silently fixing them.
4. Run the build/tests via `run_diagnostics`/`run_command` when available.
5. Summarise what moved where.
""".trimIndent(), "builtin"),
        Skill("code-review", "Review the current changes (git diff) for bugs, style and risks", """
# Code review
1. `git_diff` (and `git_status`) to see the changes.
2. For each file: correctness bugs first, then security, performance, readability.
3. Quote the exact lines and propose concrete fixes. Rank findings by severity.
4. Do not modify files unless the user asks.
""".trimIndent(), "builtin"),
    )
}

// ---------------------------------------------------------------- memory

/** Global memory (filesDir/memory.md) and per-project memory (.pocketagent/memory.md). */
class MemoryStore(private val globalFile: File) {
    fun file(scope: String, root: File?): File =
        if (scope == "global" || root == null) globalFile else File(root, ".pocketagent/memory.md")

    fun read(scope: String, root: File?): String = file(scope, root).let { if (it.isFile) it.readText() else "" }

    fun write(scope: String, root: File?, content: String, append: Boolean): String {
        val f = file(scope, root)
        f.parentFile?.mkdirs()
        if (append) {
            val cur = if (f.isFile) f.readText() else ""
            f.writeText(if (cur.isBlank()) content.trim() + "\n" else cur.trimEnd() + "\n" + content.trim() + "\n")
        } else f.writeText(content)
        return f.readText()
    }
}

// ---------------------------------------------------------------- rules

data class RuleFile(val name: String, val path: String, val description: String, val globs: List<String>, val alwaysApply: Boolean, val body: String)

/** Loads AGENTS.md, .cursorrules, .cursor/rules/(*.mdc) and global user rules. */
object Rules {
    fun globToRegex(glob: String): Regex {
        val g = glob.trim().removePrefix("./")
        val sb = StringBuilder("^")
        var i = 0
        while (i < g.length) {
            val c = g[i]
            when {
                c == '*' && i + 1 < g.length && g[i + 1] == '*' -> {
                    if (i + 2 < g.length && g[i + 2] == '/') { sb.append("(?:.*/)?"); i += 3; continue }
                    sb.append(".*"); i += 2; continue
                }
                c == '*' -> sb.append("[^/]*")
                c == '?' -> sb.append("[^/]")
                c == '{' -> sb.append("(?:")
                c == '}' -> sb.append(")")
                c == ',' && g.substring(0, i).count { it == '{' } > g.substring(0, i).count { it == '}' } -> sb.append("|")
                "\\.[]()+^$|".contains(c) -> sb.append("\\").append(c)
                else -> sb.append(c)
            }
            i++
        }
        sb.append("$")
        return Regex(sb.toString())
    }

    fun matches(globs: List<String>, path: String): Boolean {
        val p = path.removePrefix("./")
        return globs.any { g -> val r = globToRegex(g); r.matches(p) || (!g.contains('/') && r.matches(p.substringAfterLast('/'))) }
    }

    fun loadProjectRules(root: File): List<RuleFile> {
        val out = mutableListOf<RuleFile>()
        listOf("AGENTS.md", "agents.md", "Agents.md").map { File(root, it) }.firstOrNull { it.isFile }?.let {
            out += RuleFile("AGENTS.md", it.name, "Project agent instructions", emptyList(), true, it.readText().take(12_000))
        }
        File(root, ".cursorrules").takeIf { it.isFile }?.let {
            out += RuleFile(".cursorrules", ".cursorrules", "Cursor project rules", emptyList(), true, it.readText().take(12_000))
        }
        File(root, ".cursor/rules").takeIf { it.isDirectory }?.walkTopDown()?.filter { it.isFile && (it.name.endsWith(".mdc") || it.name.endsWith(".md")) }
            ?.sortedBy { it.path }?.forEach { f ->
                val d = FrontMatter.parse(f.readText())
                val globs = d.meta["globs"].orEmpty().split(',').map { it.trim().trim('"', '\'', '[', ']') }.filter { it.isNotBlank() }
                out += RuleFile(f.nameWithoutExtension, f.relativeTo(root).invariantSeparatorsPath, d.meta["description"].orEmpty(), globs,
                    d.meta["alwaysApply"]?.equals("true", true) == true, d.body.take(12_000))
            }
        return out
    }

    /**
     * Builds the rules section of the system prompt: global rules + always-apply rules in full,
     * glob rules in full when a [relevantPaths] entry matches, the rest listed by description (agent-requested).
     */
    fun buildPrompt(root: File, globalRules: String, relevantPaths: Collection<String>): String {
        val rules = loadProjectRules(root)
        return buildString {
            if (globalRules.isNotBlank()) { appendLine("# User rules (always follow)"); appendLine(globalRules.trim()); appendLine() }
            val (full, listed) = rules.partition { it.alwaysApply || (it.globs.isNotEmpty() && relevantPaths.any { p -> matches(it.globs, p) }) }
            full.forEach { r -> appendLine("# Project rule: ${r.path}${if (r.globs.isNotEmpty()) " (applies to ${r.globs.joinToString()})" else ""}"); appendLine(r.body.trim()); appendLine() }
            if (listed.isNotEmpty()) {
                appendLine("# Other project rules (read the file with read_file when relevant, or before editing files matching its globs):")
                listed.forEach { r -> appendLine("- ${r.path}: ${r.description.ifBlank { "(no description)" }}${if (r.globs.isNotEmpty()) " [globs: ${r.globs.joinToString()}]" else ""}") }
            }
        }.trim()
    }
}

// ---------------------------------------------------------------- secrets + http_request

object SecretTemplating {
    private val re = Regex("\\{\\{\\s*secret:([A-Za-z0-9_.-]+)\\s*\\}\\}")

    /** Replaces {{secret:NAME}}; throws on unknown names. */
    fun substitute(text: String, secrets: Map<String, String>): String = re.replace(text) { m ->
        secrets[m.groupValues[1]] ?: throw IllegalArgumentException("Unknown secret '${m.groupValues[1]}'. Saved secrets: ${secrets.keys.joinToString().ifEmpty { "(none)" }}")
    }

    fun names(text: String) = re.findAll(text).map { it.groupValues[1] }.toSet()

    /** Masks any secret value that leaks into output. */
    fun redact(text: String, secrets: Map<String, String>): String =
        secrets.values.filter { it.length >= 4 }.sortedByDescending { it.length }.fold(text) { acc, v -> acc.replace(v, "***") }
}

object HttpTool {
    data class Prepared(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

    fun prepare(a: JsonObject, secrets: Map<String, String>): Prepared {
        val method = (a["method"] as? JsonPrimitive)?.contentOrNull?.uppercase()?.ifBlank { null } ?: "GET"
        val url = SecretTemplating.substitute((a["url"] as? JsonPrimitive)?.contentOrNull ?: throw IllegalArgumentException("url required"), secrets)
        val headers = linkedMapOf<String, String>()
        when (val h = a["headers"]) {
            is JsonObject -> h.forEach { (k, v) -> headers[k] = SecretTemplating.substitute((v as? JsonPrimitive)?.contentOrNull ?: v.toString(), secrets) }
            is JsonPrimitive -> h.contentOrNull?.takeIf { it.isNotBlank() }?.let { s ->
                runCatching { AppJson.parseToJsonElement(s).jsonObject }.getOrNull()?.forEach { (k, v) -> headers[k] = SecretTemplating.substitute(v.jsonPrimitive.content, secrets) }
                    ?: s.lines().filter { ':' in it }.forEach { l -> headers[l.substringBefore(':').trim()] = SecretTemplating.substitute(l.substringAfter(':').trim(), secrets) }
            }
            else -> {}
        }
        val body = when (val b = a["body"]) {
            null, is JsonNull -> null
            is JsonPrimitive -> b.contentOrNull
            else -> b.toString()
        }?.let { SecretTemplating.substitute(it, secrets) }
        return Prepared(method, url, headers, body)
    }

    suspend fun execute(p: Prepared, secrets: Map<String, String>, maxChars: Int = 20_000): String {
        val ct = p.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value ?: "application/json"
        val rb = when {
            p.method == "GET" || p.method == "HEAD" -> null
            else -> (p.body ?: "").toRequestBody(ct.toMediaTypeOrNull())
        }
        val req = Request.Builder().url(p.url).apply { p.headers.forEach { (k, v) -> header(k, v) } }
            .header("User-Agent", "PocketAgent/1.0").method(p.method, rb).build()
        return Http.execute(req) { r ->
            val body = r.body?.string() ?: ""
            val out = "HTTP ${r.code} ${r.message}\n" + r.headers.filter { it.first.lowercase() in setOf("content-type", "location", "link", "x-ratelimit-remaining") }
                .joinToString("") { "${it.first}: ${it.second}\n" } + "\n" + body
            SecretTemplating.redact(if (out.length > maxChars) out.take(maxChars) + "\n...[truncated]" else out, secrets)
        }
    }
}

// ---------------------------------------------------------------- checkpoints

/** Snapshots project files (excluding .git and build output) before each agent turn, so the user can restore them. */
class Checkpoints(private val baseDir: File) {
    private val skipDirs = setOf(".git", "build", ".gradle", "node_modules", ".idea", "__pycache__", ".pocketagent-index", "target", "dist", ".venv", "venv")
    private val maxFile = 2_000_000L
    private val maxTotal = 60_000_000L

    private fun dir(chatId: Long) = File(baseDir, chatId.toString())
    fun file(chatId: Long, msgId: Long) = File(dir(chatId), "$msgId.zip")
    fun has(chatId: Long, msgId: Long) = file(chatId, msgId).isFile

    private fun eligible(root: File): Sequence<File> = root.walkTopDown()
        .onEnter { it == root || it.name !in skipDirs }
        .filter { it.isFile && it.length() <= maxFile }

    /** Returns false when the project is too large to snapshot. */
    fun create(root: File, chatId: Long, msgId: Long): Boolean {
        val files = eligible(root).toList()
        if (files.sumOf { it.length() } > maxTotal) return false
        val out = file(chatId, msgId); out.parentFile?.mkdirs()
        java.util.zip.ZipOutputStream(out.outputStream().buffered()).use { z ->
            files.forEach { f ->
                z.putNextEntry(java.util.zip.ZipEntry(f.relativeTo(root).invariantSeparatorsPath))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        // keep the newest 30 per chat
        dir(chatId).listFiles()?.sortedByDescending { it.lastModified() }?.drop(30)?.forEach { it.delete() }
        return true
    }

    /** Restores the snapshot: overwrites snapshotted files and deletes files created afterwards (outside .git/build dirs). */
    fun restore(root: File, chatId: Long, msgId: Long): Int {
        val zf = file(chatId, msgId)
        require(zf.isFile) { "Checkpoint not found" }
        val names = mutableSetOf<String>()
        var n = 0
        java.util.zip.ZipInputStream(zf.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val dest = File(root, e.name).canonicalFile
                if (!dest.path.startsWith(root.canonicalPath + File.separator)) continue
                names += e.name
                dest.parentFile?.mkdirs()
                dest.outputStream().use { z.copyTo(it) }
                n++
            }
        }
        eligible(root).toList().forEach { f -> if (f.relativeTo(root).invariantSeparatorsPath !in names) f.delete() }
        // remove now-empty directories (not skip dirs)
        root.walkBottomUp().onEnter { it == root || it.name !in skipDirs }.filter { it.isDirectory && it != root && it.list()?.isEmpty() == true && it.name !in skipDirs }.forEach { it.delete() }
        return n
    }

    fun deleteChat(chatId: Long) { dir(chatId).deleteRecursively() }
}

/** Per-project settings in .pocketagent/config.json (diagnostics command, …). */
object ProjectConfig {
    private fun f(root: File) = File(root, ".pocketagent/config.json")
    fun read(root: File): JsonObject = runCatching { AppJson.parseToJsonElement(f(root).readText()).jsonObject }.getOrDefault(buildJsonObject { })
    fun get(root: File, key: String): String? = (read(root)[key] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
    fun set(root: File, key: String, value: String) {
        val o = JsonObject(read(root) + (key to JsonPrimitive(value)))
        f(root).parentFile?.mkdirs(); f(root).writeText(AppJson.encodeToString(JsonObject.serializer(), o))
    }

    /** A sensible default diagnostics command guessed from the project's files. */
    fun guessDiagnostics(root: File): String? = when {
        File(root, "gradlew").isFile -> "sh ./gradlew --console=plain -q compileDebugKotlin 2>&1 || sh ./gradlew --console=plain -q build 2>&1"
        File(root, "package.json").isFile && File(root, "tsconfig.json").isFile -> "npx tsc --noEmit"
        File(root, "package.json").isFile -> "npm run lint --if-present && npm test --if-present"
        File(root, "Cargo.toml").isFile -> "cargo check --message-format short"
        File(root, "go.mod").isFile -> "go vet ./... && go build ./..."
        File(root, "pyproject.toml").isFile || File(root, "requirements.txt").isFile || root.listFiles()?.any { it.extension == "py" } == true ->
            "python -m pyflakes . 2>/dev/null || python -m py_compile \$(git ls-files '*.py' 2>/dev/null || find . -name '*.py')"
        else -> null
    }
}
