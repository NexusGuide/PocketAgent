package com.pocketagent.app.agent

import com.pocketagent.app.data.ChatEntity
import com.pocketagent.app.data.MessageEntity
import com.pocketagent.app.data.TerminalEntry
import java.io.File

/**
 * v1.4 batch 2: the extra @-context sources — `@terminal` (last command output), `@branch` (diff of the branch vs
 * main/master), `@chat` (another chat's summary / last messages), `@rule` (manual rules) — and nested AGENTS.md / CLAUDE.md.
 * Pure formatting so each source is unit-tested; AgentManager.resolveMentions fetches the data.
 */
object ContextSources {
    const val TERMINAL_CHARS = 8_000
    const val BRANCH_CHARS = 40_000
    const val CHAT_CHARS = 12_000
    const val RULE_CHARS = 12_000

    /** Keeps the head and the tail of a long text (the end of a log matters most). */
    fun trimMiddle(s: String, max: Int): String {
        if (s.length <= max) return s
        val head = max / 4; val tail = max - head
        return s.take(head) + "\n…[${s.length - max} chars cut]…\n" + s.takeLast(tail)
    }

    private val ansi = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]|\u001B[()][A-Za-z0-9]")
    fun stripAnsi(s: String) = s.replace(ansi, "").replace("\r\n", "\n")

    /** `@terminal`: the latest command(s) from the Terminal history (user, agent or diagnostics), newest last. */
    fun terminal(entries: List<TerminalEntry>, max: Int = TERMINAL_CHARS): String {
        if (entries.isEmpty()) return "<terminal>\n(no terminal output yet in this project)\n</terminal>"
        val per = max / entries.size.coerceAtLeast(1)
        return buildString {
            appendLine("<terminal>")
            entries.sortedBy { it.id }.forEach { e ->
                val status = when { e.running -> "still running"; e.error != null && e.exitCode == null -> "error: ${e.error}"; else -> "exit ${e.exitCode}" }
                appendLine("$ ${e.command}   (${e.source}, cwd ${e.cwd}, $status)")
                val out = (e.stdout.trimEnd() + (if (e.stderr.isNotBlank()) "\n[stderr]\n" + e.stderr.trimEnd() else "")).trim()
                appendLine(trimMiddle(stripAnsi(out).ifBlank { "(no output)" }, per))
            }
            append("</terminal>")
        }
    }

    /** `@branch`: diff of the current branch against its base (main/master). */
    fun branch(branch: String, base: String?, commits: Int, diff: String, max: Int = BRANCH_CHARS): String = buildString {
        if (base == null) {
            appendLine("<branch name=\"$branch\">")
            appendLine("(no main/master branch to compare with" + (if (branch == "main" || branch == "master") ": you are on $branch itself" else "") + ")")
        } else {
            appendLine("<branch name=\"$branch\" base=\"$base\" commits=\"$commits\">")
            append(trimMiddle(diff.ifBlank { "(no differences: $branch has no changes against $base)" }, max).trimEnd()).append('\n')
        }
        append("</branch>")
    }

    /** `@chat:<id>`: what another chat was about — its compacted summary and its last user / assistant messages. */
    fun chat(c: ChatEntity, msgs: List<MessageEntity>, max: Int = CHAT_CHARS): String = buildString {
        appendLine("<chat id=\"${c.id}\" title=\"${c.title.replace("\"", "'")}\" mode=\"${c.mode}\">")
        c.summary?.takeIf { it.isNotBlank() }?.let { appendLine("Summary of earlier messages:"); appendLine(it.trim().take(max / 2)) }
        val talk = msgs.filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() && !it.compacted }
        var budget = max - length
        val picked = ArrayList<String>()
        for (m in talk.asReversed()) {
            val line = (if (m.role == "user") "USER: " else "ASSISTANT: ") + m.content.trim().let { if (it.length > 3000) it.take(3000) + " …" else it }
            if (budget - line.length < 0 && picked.isNotEmpty()) break
            picked += line; budget -= line.length
            if (picked.size >= 12) break
        }
        if (picked.isEmpty() && c.summary.isNullOrBlank()) appendLine("(this chat has no messages)")
        else if (picked.isNotEmpty()) { appendLine("Last messages:"); picked.asReversed().forEach { appendLine(it) } }
        append("</chat>")
    }

    /** `@rule:<name>` (or `@rule` = every manual rule): the rule bodies, framed as repository content. */
    fun rules(rules: List<RuleFile>, name: String?): String {
        val pick = if (name.isNullOrBlank()) rules.filter { it.manual } else rules.filter { it.name.equals(name, true) || it.path.equals(name, true) }
        if (pick.isEmpty()) return "<rule>\n(no " + (if (name.isNullOrBlank()) "manual rules" else "rule named $name") + " in .cursor/rules or .pocketagent/rules)\n</rule>"
        return pick.joinToString("\n") { r -> com.pocketagent.app.util.Untrusted.wrap(r.path + " (rule the user attached with @rule)", r.body.take(RULE_CHARS)) }
    }

    /** Names offered after "@rule:" — manual rules first, then the other rules from the rules folders. */
    fun ruleNames(rules: List<RuleFile>): List<String> = rules.filter { it.fromRulesDir }.sortedBy { !it.manual }.map { it.name }.distinct()
}

/** v1.4 batch 2: AGENTS.md / CLAUDE.md in sub-folders: the one closest to each file the agent works on. */
object NestedAgents {
    val NAMES = listOf("AGENTS.md", "agents.md", "CLAUDE.md")
    const val MAX_FILES = 4
    const val MAX_CHARS = 8_000

    /**
     * For each of [paths] (relative to [root]): the nearest AGENTS.md / CLAUDE.md in its folder or a parent folder below the
     * root (the root's own files are loaded as project rules already). Distinct, closest-first per path, at most [MAX_FILES].
     */
    fun find(root: File, paths: Collection<String>): List<File> {
        val r = root.canonicalFile
        val out = LinkedHashSet<File>()
        for (p in paths) {
            if (out.size >= MAX_FILES) break
            var dir: File? = File(r, p.removePrefix("./").removePrefix("/")).let { f -> if (f.isDirectory) f else f.parentFile }
            while (dir != null) {
                val cur: File = dir
                val d = runCatching { cur.canonicalFile }.getOrNull() ?: break
                if (d == r || !d.path.startsWith(r.path + File.separator)) break
                val hit = NAMES.map { File(d, it) }.firstOrNull { it.isFile && !com.pocketagent.app.util.SafeWalk.isLink(it) }
                if (hit != null) { out += hit; break }
                dir = d.parentFile
            }
        }
        return out.toList()
    }

    /** The prompt section for [files] (empty when none). */
    fun section(root: File, files: List<File>): String {
        if (files.isEmpty()) return ""
        val r = root.canonicalFile
        return buildString {
            appendLine("Folder instructions (nearest AGENTS.md / CLAUDE.md to the files you are working on; they apply inside their folder):")
            files.forEach { f ->
                val rel = f.relativeTo(r).invariantSeparatorsPath
                val dir = rel.substringBeforeLast('/', "")
                appendLine(com.pocketagent.app.util.Untrusted.wrap("$rel (applies to $dir/)", runCatching { f.readText() }.getOrDefault("").take(MAX_CHARS)))
            }
        }.trim()
    }
}
