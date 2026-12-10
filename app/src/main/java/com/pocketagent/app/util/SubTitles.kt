package com.pocketagent.app.util

/**
 * v1.3.2: short human titles for sub-agent rows (pure; unit-tested). The raw spawn_subagent task is a long instruction
 * ("Review GitHub repo X (use [ask] github_read_repo tool, repo=\"X\") …"); the row shows a title instead and the full
 * task on tap. When several sibling tasks share the same opening, each title is taken from the part that differs.
 */
object SubTitles {
    const val MAX = 40

    private val brackets = Regex("\\[[^\\]]*\\]|\\([^)]*\\)|\\{[^\\}]*\\}")
    private val toolHint = Regex("\\b(use|using|via|call|with)\\s+(the\\s+)?[a-z]+(_[a-z]+)+(\\s+tool)?\\b", RegexOption.IGNORE_CASE)
    private val snake = Regex("\\b[a-z]+(_[a-z]+)+\\b")
    private val kv = Regex("\\b\\w+=\\S+")
    private val quotes = Regex("[\"'“”‘’`«»]")
    private val clauseEnd = Regex("[.:;!?\\n—]|\\s[-–]\\s|،|؛")

    /** Title for one task; [explicit] (the spawn's `title` argument) wins when given. */
    fun of(task: String, explicit: String? = null): String {
        explicit?.let { clean(it) }?.takeIf { it.isNotBlank() }?.let { return cut(it) }
        val c = clean(task)
        val first = clauseEnd.split(c).map { it.trim() }.firstOrNull { it.length >= 3 } ?: c
        return cut(first.ifBlank { task.trim() })
    }

    /** Titles for sibling sub-agents: duplicates are re-derived from what follows their shared opening. */
    fun forAll(tasks: List<Pair<String, String?>>): List<String> {
        val titles = tasks.map { (t, e) -> of(t, e) }.toMutableList()
        val groups = titles.indices.groupBy { titles[it] }.values.filter { it.size > 1 }
        for (g in groups) {
            val cleaned = g.map { clean(tasks[it].first) }
            val prefix = commonWordPrefix(cleaned)
            g.forEachIndexed { k, idx ->
                val rest = cleaned[k].substring(prefix).trimStart(' ', ',', ':', '-', '—', '.', ';')
                if (rest.isNotBlank()) titles[idx] = of(rest)
            }
            // still identical (tasks really are the same): number them so rows stay distinguishable
            if (g.map { titles[it] }.toSet().size == 1) g.forEachIndexed { k, idx -> titles[idx] = cut(titles[idx], MAX - 4) + " #${k + 1}" }
        }
        return titles
    }

    /** Normalized task text used to detect duplicate spawns in one turn. */
    fun normalized(task: String): String = task.lowercase().replace(Regex("\\s+"), " ").trim()

    private fun clean(s: String): String {
        var t = s.replace(brackets, " ")
        t = t.replace(toolHint, " ").replace(kv, " ").replace(snake, " ").replace(quotes, "")
        return t.replace(Regex("[ \\t]+"), " ").replace(Regex(" +([,.;:])"), "$1").replace(Regex("^[\\s,.;:–-]+"), "").trim()
    }

    private fun cut(s: String, max: Int = MAX): String {
        val t = s.trim().trimEnd(',', ';', ':', '-', '—')
        if (t.length <= max) return t
        val sp = t.lastIndexOf(' ', max - 1)
        return (if (sp >= max / 2) t.substring(0, sp) else t.substring(0, max - 1)).trimEnd(',', ';', ':', '-') + "…"
    }

    /** Length of the longest common prefix ending at a word boundary. */
    private fun commonWordPrefix(list: List<String>): Int {
        if (list.isEmpty()) return 0
        var n = list.minOf { it.length }
        for (s in list) { var i = 0; while (i < n && s[i] == list[0][i]) i++; n = i }
        if (list.all { it.length == n }) return n
        while (n > 0 && list[0][n - 1] != ' ' && list.any { it.length > n && it[n] != ' ' }) n--
        return n
    }
}
