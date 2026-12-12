package com.pocketagent.app.agent

import com.pocketagent.app.data.AppJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.io.File

/**
 * v1.4 batch 2: Plan mode produces a real plan file. The final answer of a Plan-mode run is saved to
 * `.pocketagent/plans/<slug>.md` in the project (editable in the editor); a note under the answer carries its path and the
 * «ساختش کن / Build plan» button, which switches the chat to Agent mode with the plan pinned into the context and seeds the
 * to-do list from the plan's steps.
 */
object Plans {
    const val DIR = ".pocketagent/plans"
    /** System note under the plan answer: MARKER + relative path (hidden from the model, rendered as the plan card). */
    const val MARKER = "📋plan:"
    const val MAX_SLUG = 48
    const val MAX_PINNED_CHARS = 16_000

    fun note(relPath: String) = MARKER + relPath
    fun parseNote(content: String?): String? = content?.takeIf { it.startsWith(MARKER) }?.removePrefix(MARKER)?.trim()?.ifEmpty { null }

    /** File-name slug: letters and digits of any script, hyphen-separated, lower case, at most [MAX_SLUG] chars. */
    fun slug(title: String?, now: Long = System.currentTimeMillis()): String {
        val s = (title ?: "").lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), "-")
            .trim('-').take(MAX_SLUG).trim('-')
        return s.ifEmpty { "plan-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date(now)) }
    }

    /** A title for the plan: its first heading (without "Plan:"), else the request's first line. */
    fun title(plan: String, request: String?): String {
        val h = plan.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("#") }?.trimStart('#')?.trim()
            ?.replace(Regex("^(implementation\\s+)?plan\\s*[:：-]\\s*", RegexOption.IGNORE_CASE), "")?.replace(Regex("^(برنامه|نقشه|پلن)\\s*[:：-]\\s*"), "")
            ?.replace(Regex("[*`_]"), "")?.trim()
        return h?.takeIf { it.length >= 3 } ?: request?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(80) ?: ""
    }

    /** Free file in [root]/.pocketagent/plans for [slug] ("x.md", "x-2.md", …). */
    fun freeFile(root: File, slug: String): File {
        val dir = File(root, DIR)
        var f = File(dir, "$slug.md"); var n = 2
        while (f.exists()) { f = File(dir, "$slug-$n.md"); n++ }
        return f
    }

    /**
     * Saves [plan] for a chat. [existingRel]: the chat's previous plan file (re-planning in the same chat updates it);
     * otherwise a new unique file named after the plan. Atomic write. Returns the path relative to [root].
     */
    fun save(root: File, plan: String, request: String?, existingRel: String? = null, now: Long = System.currentTimeMillis()): String {
        val f = existingRel?.let { resolve(root, it) } ?: freeFile(root, slug(title(plan, request), now))
        val body = plan.trim().let { p -> if (p.lineSequence().firstOrNull()?.trimStart()?.startsWith("#") == true) p else "# " + title(plan, request).ifBlank { "Plan" } + "\n\n" + p }
        com.pocketagent.app.util.AtomicFiles.writeText(f, body + "\n")
        return f.canonicalFile.relativeTo(root.canonicalFile).invariantSeparatorsPath
    }

    /** The plan file for [rel] when it is inside the project's plans folder (no escaping via ../ or symlinks), else null. */
    fun resolve(root: File, rel: String): File? {
        val r = root.canonicalFile
        val dir = File(r, DIR).canonicalFile
        val f = File(r, rel.trim().removePrefix("/")).canonicalFile
        if (!f.path.startsWith(dir.path + File.separator) || !f.name.endsWith(".md")) return null
        return f
    }

    /** Whether a Plan-mode answer is a plan worth saving (not a short question / chit-chat). */
    fun looksLikePlan(text: String?): Boolean {
        val t = text?.trim() ?: return false
        return steps(t).size >= 2 || (t.length >= 400 && t.lines().count { it.trimStart().startsWith("#") || it.trimStart().startsWith("- ") } >= 3)
    }

    private val numbered = Regex("^ {0,3}(\\d{1,3})[.)]\\s+(.+)$")
    private val checkbox = Regex("^ {0,3}[-*]\\s+\\[[ xX]\\]\\s+(.+)$")
    private val stepHeading = Regex("^#{2,4}\\s+(?:(?:step|phase|گام|مرحله)\\s*\\d+\\s*[:.)-]?\\s*|\\d+[.)]\\s+)(.+)$", RegexOption.IGNORE_CASE)
    private val stepsSection = Regex("(step|implementation|plan|todo|to-do|tasks|مراحل|گام|برنامه|کارها)", RegexOption.IGNORE_CASE)

    private fun clean(s: String) = s.replace(Regex("\\*\\*|__|`"), "").replace(Regex("\\s+"), " ").trim().trimEnd(':').take(200)

    /**
     * The plan's steps, in order: "## Step 1: …" / "### 2. …" headings when there are any, else `- [ ]` checkboxes, else the
     * top-level numbered list (the one under a "Steps"/"Plan"/«مراحل» heading when there are several, else the longest).
     * Nested items (indented 4+ spaces) are left out. At most [Todos]' 30 items.
     */
    fun steps(plan: String): List<String> {
        val lines = plan.lines()
        var inCode = false
        val heads = ArrayList<String>(); val boxes = ArrayList<String>()
        data class Group(val heading: String?, val items: MutableList<String>)
        val groups = ArrayList<Group>()
        var heading: String? = null
        var current: Group? = null
        for (raw in lines) {
            val l = raw.trimEnd()
            if (l.trimStart().startsWith("```")) { inCode = !inCode; continue }
            if (inCode) continue
            stepHeading.find(l)?.let { heads += clean(it.groupValues[1]) }
            if (l.trimStart().startsWith("#")) { heading = l.trimStart('#', ' '); current = null; continue }
            checkbox.find(l)?.let { boxes += clean(it.groupValues[1]) }
            val n = numbered.find(l)
            if (n != null) {
                val g = current ?: Group(heading, ArrayList()).also { groups += it; current = it }
                g.items += clean(n.groupValues[2])
            } else if (l.isNotBlank() && !l.startsWith("    ") && !l.startsWith("\t") && !l.trimStart().startsWith("-") && !l.trimStart().startsWith("*")) {
                // a paragraph ends the list (indented continuation lines and nested bullets do not)
                if (current != null && !raw.startsWith(" ")) current = null
            }
        }
        val out = when {
            heads.size >= 2 -> heads
            boxes.size >= 2 -> boxes
            groups.isNotEmpty() -> (groups.lastOrNull { g -> g.heading != null && stepsSection.containsMatchIn(g.heading) && g.items.size >= 2 }
                ?: groups.maxByOrNull { it.items.size })!!.items
            else -> emptyList()
        }
        return out.filter { it.isNotBlank() }.take(Todos.MAX_ITEMS)
    }

    /** To-do items seeded from the plan's steps (all pending), or null when no steps can be found. */
    fun seedTodos(plan: String): List<TodoItem>? = steps(plan).takeIf { it.isNotEmpty() }
        ?.mapIndexed { i, s -> TodoItem((i + 1).toString(), s, TodoItem.PENDING) }

    /** The pinned-plan section of the system prompt (every step, also after compaction). */
    fun systemSection(rel: String, body: String): String = buildString {
        appendLine("# Pinned plan ($rel) — the user approved this plan and asked you to build it")
        appendLine("Implement it step by step in order. Keep the to-do list (todo_write) in sync with the plan's steps, marking each step done when finished. If the plan turns out wrong, say so and adapt; do not silently skip steps.")
        appendLine("<plan path=\"$rel\">")
        appendLine(if (body.length > MAX_PINNED_CHARS) body.take(MAX_PINNED_CHARS) + "\n…[plan truncated; read the file for the rest]" else body.trimEnd())
        append("</plan>")
    }

    /** Extra context of the «Build plan» message (the plan is also pinned in the system prompt). */
    fun buildContext(rel: String, steps: Int): String =
        "<build_plan path=\"$rel\">Switch to implementation: build the pinned plan now" + (if (steps > 0) " (its $steps steps are already in your to-do list)" else "") + ".</build_plan>"
}

/** Per-chat plan state: the chat's plan file and whether it is pinned into the Agent context ([dir]/<chatId>.json). */
class PlanStore(private val dir: File) {
    @Serializable data class State(val path: String, val pinned: Boolean = false)

    private val _states = MutableStateFlow<Map<Long, State>>(emptyMap())
    val states: StateFlow<Map<Long, State>> = _states

    private fun file(chatId: Long) = File(dir, "$chatId.json")

    fun get(chatId: Long): State? {
        _states.value[chatId]?.let { return it }
        val s = runCatching { AppJson.decodeFromString(State.serializer(), file(chatId).readText()) }.getOrNull() ?: return null
        _states.update { it + (chatId to s) }
        return s
    }

    fun put(chatId: Long, s: State) {
        dir.mkdirs()
        com.pocketagent.app.util.AtomicFiles.writeText(file(chatId), AppJson.encodeToString(State.serializer(), s))
        _states.update { it + (chatId to s) }
    }

    fun pinned(chatId: Long): State? = get(chatId)?.takeIf { it.pinned }
    fun setPinned(chatId: Long, pinned: Boolean) { get(chatId)?.let { put(chatId, it.copy(pinned = pinned)) } }
    fun delete(chatId: Long) { file(chatId).delete(); _states.update { it - chatId } }
}
