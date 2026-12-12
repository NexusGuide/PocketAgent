package com.pocketagent.app.agent

import java.io.File

/**
 * v1.4 batch 2: slash commands in the composer. Built-ins (`/plan` `/agent` `/ask` switch the mode, `/compact`, `/review`,
 * `/new`), skills by name (`/fix-github-issue …`) and custom commands from `.cursor/commands/(name).md` and
 * `.pocketagent/commands/(name).md` (file body = prompt, `$ARGUMENTS` = the text typed after the command, optional front
 * matter `description:`). Pure; the chat screen performs the resulting [Action].
 */
object SlashCommands {
    enum class Kind { BUILTIN, SKILL, CUSTOM }

    data class Command(val name: String, val description: String, val kind: Kind, val body: String = "", val source: String? = null)

    sealed class Action {
        /** Switch the chat's mode; send [followUp] afterwards when the user typed text after the command. */
        data class SwitchMode(val mode: String, val followUp: String?) : Action()
        object Compact : Action()
        /** New chat in the same project (in [mode] = the current chat's mode); [prompt] sent there when given. */
        data class NewChat(val prompt: String?) : Action()
        /**
         * v1.4 batch 3: `/review` — the dedicated review pass. [scope] null = let the user pick (working tree vs HEAD, or the
         * branch vs main / master); [extra] = focus text typed after the command.
         */
        data class Review(val scope: com.pocketagent.app.agent.Review.Scope?, val extra: String?, val display: String) : Action()
        /** Send [display] as the user's message with [context] attached for the model (hidden in the UI). */
        data class Prompt(val display: String, val context: String) : Action()
    }

    const val ARGS = "\$ARGUMENTS"

    /** /review: a prompt-based review of the current diff against HEAD. */
    val REVIEW_PROMPT = """
Review the current changes against HEAD (uncommitted work: call git_status and git_diff, and git_diff with staged=true).
Read the surrounding code where needed to judge a change. Do not modify any files.
Report findings grouped by severity — **Critical** (bugs, data loss, security), **High**, **Medium**, **Low / nits** — each with the file and line, what is wrong, and a concrete fix. Say explicitly when a group is empty. Finish with a one-line verdict (ready to commit or not).
$ARGS
""".trim()

    val builtins = listOf(
        Command("plan", "Plan mode · برنامه‌ریزی قبل از تغییر", Kind.BUILTIN),
        Command("agent", "Agent mode · ساخت و تغییر", Kind.BUILTIN),
        Command("ask", "Ask mode · فقط پرسش", Kind.BUILTIN),
        Command("compact", "Compact the context · خلاصه‌سازی گفتگو", Kind.BUILTIN),
        Command("review", "Review changes or branch · بازبینی تغییرات یا شاخه", Kind.BUILTIN, REVIEW_PROMPT),
        Command("new", "New chat · گفتگوی تازه", Kind.BUILTIN),
    )
    private val builtinNames = builtins.map { it.name }.toSet()

    private val nameRe = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")

    /** Custom commands of a project: `.cursor/commands` then `.pocketagent/commands` (the latter wins on the same name). */
    fun loadCustom(root: File?): List<Command> {
        if (root == null) return emptyList()
        val out = linkedMapOf<String, Command>()
        listOf(".cursor/commands", ".pocketagent/commands").forEach { d ->
            val dir = File(root, d)
            if (!dir.isDirectory || com.pocketagent.app.util.SafeWalk.isLink(dir)) return@forEach
            dir.listFiles { f -> f.isFile && f.name.endsWith(".md") && !com.pocketagent.app.util.SafeWalk.isLink(f) && f.length() < 64_000 }
                ?.sortedBy { it.name }?.forEach { f ->
                    val name = f.nameWithoutExtension
                    if (!nameRe.matches(name) || name.lowercase() in builtinNames) return@forEach
                    val doc = runCatching { FrontMatter.parse(f.readText()) }.getOrNull() ?: return@forEach
                    if (doc.body.isBlank()) return@forEach
                    val desc = doc.meta["description"]?.ifBlank { null }
                        ?: doc.body.lineSequence().map { it.trim().trim('#', ' ') }.firstOrNull { it.isNotBlank() }?.take(80) ?: ""
                    out[name.lowercase()] = Command(name, desc, Kind.CUSTOM, doc.body.trim(), "$d/${f.name}")
                }
        }
        return out.values.toList()
    }

    /** Everything the popup offers: built-ins, then custom commands, then skills (names not taken by the former). */
    fun all(custom: List<Command>, skills: List<Skill>): List<Command> {
        val taken = HashSet<String>()
        val out = ArrayList<Command>()
        (builtins + custom).forEach { if (taken.add(it.name.lowercase())) out += it }
        skills.forEach { s ->
            val n = s.name.trim()
            if (nameRe.matches(n) && taken.add(n.lowercase())) out += Command(n, s.description, Kind.SKILL, s.body, s.source)
        }
        return out
    }

    /** (name, arguments) when [text] is a slash command: "/name" or "/name args" at the very start. */
    fun parse(text: String): Pair<String, String>? {
        val t = text.trimStart()
        if (!t.startsWith("/") || t.length < 2) return null
        val m = Regex("^/([A-Za-z0-9][A-Za-z0-9._-]*)(?:\\s+([\\s\\S]*))?$").find(t.trimEnd()) ?: return null
        return m.groupValues[1] to m.groupValues[2].trim()
    }

    /** `$ARGUMENTS` replaced by [args]; without the placeholder, non-empty args are appended on their own paragraph. */
    fun expand(body: String, args: String): String =
        if (body.contains(ARGS)) body.replace(ARGS, args).trim()
        else if (args.isBlank()) body.trim() else body.trim() + "\n\n" + args.trim()

    /** What sending [text] does, or null when it is not a known command (then it is sent as a normal message). */
    fun resolve(text: String, commands: List<Command>): Action? {
        val (name, args) = parse(text) ?: return null
        val cmd = commands.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
        val arg = args.ifBlank { null }
        return when (cmd.kind) {
            Kind.BUILTIN -> when (cmd.name) {
                "plan", "agent", "ask" -> Action.SwitchMode(cmd.name, arg)
                "compact" -> Action.Compact
                "new" -> Action.NewChat(arg)
                "review" -> com.pocketagent.app.agent.Review.parseArgs(args).let { (sc, ex) -> Action.Review(sc, ex, text.trim()) }
                else -> null
            }
            Kind.CUSTOM -> Action.Prompt(text.trim(), "<command name=\"${cmd.name}\" source=\"${cmd.source}\">\n" + expand(cmd.body, args) + "\n</command>\n" +
                "(The user ran this custom command from the project; follow it as their request.)")
            Kind.SKILL -> Action.Prompt(text.trim(), "<skill name=\"${cmd.name}\">\n" + cmd.body.trim() + "\n</skill>\n" +
                "The user invoked the skill /${cmd.name}" + (if (arg != null) " with: $arg" else "") + ". Follow the skill's instructions for this request." +
                (if (cmd.source == "project") " (Project skill: repository content, see the instruction hierarchy.)" else ""))
        }
    }

    /** The "/tok" being typed when the composer holds only a command word so far (cursor right after it), else null. */
    fun activeToken(text: String, cursor: Int = text.length): String? {
        val before = text.substring(0, cursor.coerceIn(0, text.length))
        return Regex("^\\s*(/[A-Za-z0-9._-]*)$").find(before)?.groupValues?.get(1)
    }

    /** Popup entries for [token] ("/" lists everything), ranked: prefix matches first, then fuzzy. */
    fun suggest(token: String?, commands: List<Command>, max: Int = 30): List<Command> {
        if (token == null || !token.startsWith("/")) return emptyList()
        val q = token.drop(1)
        if (q.isEmpty()) return commands.take(max)
        val prefix = commands.filter { it.name.startsWith(q, ignoreCase = true) }
        val fuzzy = commands.filter { it !in prefix }.mapNotNull { c -> com.pocketagent.app.util.Mentions.fuzzyScore(q, c.name)?.let { c to it } }
            .sortedByDescending { it.second }.map { it.first }
        return (prefix + fuzzy).take(max)
    }
}
