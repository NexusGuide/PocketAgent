package com.pocketagent.app.util

// v1.2 part-4 hotfix (device test on Xiaomi HyperOS): pure logic for the background tip card, command approval
// summaries, the agent loop's stop rule and crash reports. Unit-tested in HotfixTest.

/** "Allow background work" tip in chat. */
object BgTip {
    enum class Action { BATTERY, AUTOSTART, NONE }

    /**
     * Battery exemption is read from PowerManager on every resume; MIUI/HyperOS autostart cannot be read, so it counts
     * as done once the user came back from its settings page. × hides the card for good.
     */
    fun shouldShow(dismissed: Boolean, batteryOk: Boolean, needsAutostart: Boolean, autostartDone: Boolean): Boolean =
        !dismissed && next(batteryOk, needsAutostart, autostartDone) != Action.NONE

    fun next(batteryOk: Boolean, needsAutostart: Boolean, autostartDone: Boolean): Action = when {
        !batteryOk -> Action.BATTERY
        needsAutostart && !autostartDone -> Action.AUTOSTART
        else -> Action.NONE
    }

    /** Called on resume: the autostart page was opened before → mark autostart as done (persisted by the caller). */
    fun autostartDoneAfterResume(openedAutostartPage: Boolean, autostartDone: Boolean) = autostartDone || openedAutostartPage
}

/** What a command can do, for the approval card's chips. */
enum class Risk { READ_ONLY, CHANGES_FILES, NETWORK, DELETES;
    companion object {
        /** Model-given level: "read-only" / "read_only" / "changes files" / "network" / "deletes" (also Persian words). */
        fun parse(s: String?): Risk? {
            val t = s?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return when {
                t.isEmpty() -> null
                t.startsWith("read") || t.contains("خواندن") -> READ_ONLY
                t.startsWith("delete") || t.contains("حذف") -> DELETES
                t.startsWith("net") || t.contains("اینترنت") || t.contains("شبکه") -> NETWORK
                t.startsWith("change") || t.startsWith("write") || t.contains("تغییر") -> CHANGES_FILES
                else -> null
            }
        }
    }
}

/**
 * Plain-language explanation of a shell command for people who don't read shell: splits on ; && || | (outside quotes),
 * maps common commands to short phrases ("دانلود ریپو zirnevis", "خواندن فایل package.json", "شمردن خطوط"…) and
 * classifies the risk; read-only when every part is read-only. Used when the model gives no explanation.
 */
object CommandSummary {
    data class Part(val phrase: String, val risk: Set<Risk>)

    /** Splits on ; && || | outside quotes. Returns (segment, pipedFromPrevious). */
    fun segments(cmd: String): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        val cur = StringBuilder(); var q: Char? = null; var piped = false; var i = 0
        fun flush(nextPiped: Boolean) { val s = cur.toString().trim(); if (s.isNotEmpty()) out += s to piped; cur.setLength(0); piped = nextPiped }
        while (i < cmd.length) {
            val c = cmd[i]
            if (q != null) { cur.append(c); if (c == '\\' && q == '"' && i + 1 < cmd.length) { cur.append(cmd[i + 1]); i += 2; continue }; if (c == q) q = null; i++; continue }
            when {
                c == '\\' && i + 1 < cmd.length -> { cur.append(c).append(cmd[i + 1]); i++ }
                c == '\'' || c == '"' -> { q = c; cur.append(c) }
                c == ';' || c == '\n' -> flush(false)
                c == '&' && cmd.getOrNull(i + 1) == '&' -> { flush(false); i++ }
                c == '|' && cmd.getOrNull(i + 1) == '|' -> { flush(false); i++ }
                c == '|' -> flush(true)
                else -> cur.append(c)
            }
            i++
        }
        flush(false)
        return out
    }

    private val redirect = Regex("""^(\d?>>?|&>|\d?<|\d>&\d)""")
    private fun words(seg: String): List<String> = Regex("""'[^']*'|"(?:\\.|[^"\\])*"|\S+""").findAll(seg).map { it.value }.toList()
    private fun unq(w: String) = w.trim('\'', '"')

    /** Writes to a real file via > or >> (not /dev/null, not 2>&1). */
    private fun writesFile(seg: String): Boolean = Regex("""(?<![0-9&])>>?\s*(?!&|/dev/null)\S""").containsMatchIn(seg.replace(Regex("""\d>&\d|2>\s*/dev/null|>\s*/dev/null"""), ""))

    private fun repoName(url: String) = unq(url).trimEnd('/').substringAfterLast('/').substringAfterLast(':').removeSuffix(".git")
    private fun base(p: String) = unq(p).trimEnd('/').substringAfterLast('/').ifEmpty { unq(p) }
    /** A concrete file name, or null for variables / globs ("$f", "*.js"). */
    private fun name(p: String?): String? = p?.let { base(it) }?.takeIf { !it.contains('$') && !it.contains('*') && it.isNotEmpty() }

    private val R = setOf(Risk.READ_ONLY); private val C = setOf(Risk.CHANGES_FILES); private val N = setOf(Risk.NETWORK); private val D = setOf(Risk.DELETES)

    fun part(seg0: String, piped: Boolean, fa: Boolean): Part? {
        var seg = seg0.trim()
        if (seg.startsWith("do ")) seg = seg.removePrefix("do ").trim()
        if (seg.startsWith("then ")) seg = seg.removePrefix("then ").trim()
        var w = words(seg).filterNot { redirect.containsMatchIn(it) }.dropWhile { it.contains('=') && !it.startsWith("-") }
        if (w.firstOrNull() == "sudo") w = w.drop(1)
        if (w.firstOrNull() == "xargs") w = w.drop(1).dropWhile { it.startsWith("-") || it.toIntOrNull() != null }
        val c = w.firstOrNull()?.let(::unq) ?: return null
        val args = w.drop(1).map(::unq)
        val files = args.filter { !it.startsWith("-") }
        val sub = args.firstOrNull()
        fun t(f: String, e: String, r: Set<Risk>) = Part(if (fa) f else e, if (writesFile(seg)) r - Risk.READ_ONLY + Risk.CHANGES_FILES else r)
        return when (c) {
            "echo", "printf" -> if (writesFile(seg)) t("نوشتن در فایل", "Write to a file", C) else null
            "cd", "true", "set", "export", "sleep", "for", "done", "fi", "if", "else", "while", "{", "}", ":" -> null
            "tee" -> t("نوشتن در فایل", "Write to a file", C)
            "head", "tail", "sort", "uniq", "cut", "awk", "tr", "more", "column", "nl" ->
                if (piped) null else name(files.lastOrNull { it.toIntOrNull() == null })?.let { t("خواندن فایل $it", "Read $it", R) } ?: t("نمایش خروجی", "Show output", R)
            "grep", "rg", "ag" -> if (piped) t("فیلتر کردن نتیجه", "Filter the result", R) else t("جستجو در فایل‌ها", "Search in files", R)
            "wc" -> t("شمردن خطوط", "Count lines", R)
            "sed" -> if (args.any { it.startsWith("-i") }) t("ویرایش متن فایل", "Edit file text", C) else t("پردازش متن", "Process text", R)
            "git" -> when (sub) {
                "clone" -> args.drop(1).firstOrNull { !it.startsWith("-") && (it.contains("/") || it.contains(":")) }
                    ?.let { t("دانلود ریپو ${repoName(it)}", "Download the ${repoName(it)} repo", N + C) } ?: t("دانلود ریپو", "Download a repo", N + C)
                "log" -> t("دیدن تاریخچهٔ تغییرات", "See the change history", R)
                "status" -> t("دیدن وضعیت تغییرات", "See what changed", R)
                "diff", "show" -> t("دیدن جزئیات تغییرات", "See the changes in detail", R)
                "branch" -> if (args.drop(1).any { it == "-d" || it == "-D" }) t("حذف شاخه", "Delete a branch", D) else t("دیدن شاخه‌ها", "List branches", R)
                "remote" -> t("دیدن آدرس ریپو", "See the repo address", R)
                "pull", "fetch" -> t("گرفتن تغییرات تازه از گیت‌هاب", "Get new changes from GitHub", N + C)
                "push" -> t("فرستادن تغییرات به گیت‌هاب", "Send changes to GitHub", N)
                "commit" -> t("ثبت تغییرات", "Save a commit", C)
                "add" -> t("آماده کردن تغییرات برای ثبت", "Stage changes", C)
                "checkout", "switch" -> t("رفتن به شاخهٔ دیگر", "Switch branch", C)
                "reset", "clean" -> t("دور ریختن تغییرات", "Discard changes", D)
                else -> t("دستور گیت", "Git command", C)
            }
            "ls", "tree", "find", "dir", "fd" -> if (args.contains("-delete")) t("حذف فایل‌ها", "Delete files", D) else t("فهرست فایل‌ها", "List files", R)
            "cat", "bat", "less" -> if (files.size == 1) name(files[0])?.let { t("خواندن فایل $it", "Read $it", R) } ?: t("خواندن فایل‌ها", "Read files", R)
                else t("خواندن فایل‌ها", "Read files", R)
            "du", "df", "stat", "file" -> t("دیدن اندازهٔ فایل‌ها", "Check sizes", R)
            "pwd", "whoami", "uname", "which", "env", "date", "id", "type", "command" -> t("دیدن اطلاعات سیستم", "Show system info", R)
            "npm", "pnpm", "yarn", "bun" -> when {
                sub == null || sub == "install" || sub == "i" || sub == "ci" || sub == "add" -> t("نصب پکیج‌ها", "Install packages", N + C)
                sub == "test" || args.getOrNull(1) == "test" -> t("اجرای تست‌ها", "Run the tests", C)
                sub == "run" && args.getOrNull(1) == "build" || sub == "build" -> t("ساخت پروژه", "Build the project", C)
                sub == "start" || args.getOrNull(1) in setOf("dev", "start", "serve") -> t("اجرای سرور توسعه", "Start the dev server", C)
                sub == "ls" || sub == "list" || sub == "view" || sub == "outdated" -> t("دیدن پکیج‌ها", "List packages", R)
                else -> t("اجرای اسکریپت $c", "Run a $c script", C)
            }
            "npx" -> t("اجرای ابزار ${sub ?: ""}".trim(), "Run ${sub ?: "a tool"}", C + N)
            "pip", "pip3" -> if (sub == "list" || sub == "show" || sub == "freeze") t("دیدن پکیج‌های پایتون", "List Python packages", R) else t("نصب پکیج‌های پایتون", "Install Python packages", N + C)
            "pytest", "jest", "vitest" -> t("اجرای تست‌ها", "Run the tests", C)
            "python", "python3", "node", "deno", "ruby", "php", "bash", "sh" -> when {
                args.contains("--version") || args.contains("-V") || args.contains("-v") -> t("دیدن نسخهٔ $c", "Check the $c version", R)
                args.contains("--check") || args.contains("-n") || (args.contains("-m") && args.contains("py_compile")) -> t("بررسی خطاهای کد", "Check the code for errors", R)
                else -> files.firstOrNull()?.let { t("اجرای برنامهٔ ${base(it)}", "Run ${base(it)}", C) } ?: t("اجرای $c", "Run $c", C)
            }
            "./gradlew", "gradlew", "gradle", "make", "cargo", "go", "mvn" -> t("ساخت / اجرای پروژه", "Build / run the project", C)
            "mkdir" -> t("ساخت پوشه", "Create a folder", C)
            "touch" -> t("ساخت فایل", "Create a file", C)
            "rm", "rmdir", "unlink" -> t("حذف " + (files.firstOrNull()?.let { base(it) } ?: "فایل‌ها"), "Delete " + (files.firstOrNull()?.let { base(it) } ?: "files"), D)
            "cp" -> t("کپی فایل‌ها", "Copy files", C)
            "mv" -> t("جابه‌جایی / تغییر نام فایل", "Move / rename files", C)
            "chmod", "chown" -> t("تغییر دسترسی فایل", "Change file permissions", C)
            "curl", "wget", "http" -> t("دریافت از اینترنت", "Fetch from the internet", N + (if (args.any { it == "-o" || it == "-O" }) C else R))
            "pkg", "apt", "apt-get", "apk" -> t("نصب برنامه", "Install software", N + C)
            "kill", "pkill" -> t("متوقف کردن برنامه", "Stop a program", C)
            "tar", "unzip", "zip", "gzip" -> t("فشرده‌سازی / باز کردن فایل", "Pack / unpack files", C)
            else -> t("اجرای ${base(c)}", "Run ${base(c)}", C)
        }
    }

    fun parts(cmd: String, fa: Boolean): List<Part> = segments(cmd).mapNotNull { (s, p) -> part(s, p, fa) }.distinctBy { it.phrase }

    /** Combined risk of the command; READ_ONLY only when every part is read-only. Empty command → read-only. */
    fun risks(parts: List<Part>): Set<Risk> {
        val all = parts.flatMap { it.risk }.toSet()
        return if (all.isEmpty() || all == setOf(Risk.READ_ONLY)) setOf(Risk.READ_ONLY) else all - Risk.READ_ONLY
    }
    fun isReadOnly(cmd: String) = risks(parts(cmd, false)) == setOf(Risk.READ_ONLY)

    /** One line: "دانلود ریپو zirnevis، دیدن اندازهٔ فایل‌ها و فهرست فایل‌ها". */
    fun describe(cmd: String, fa: Boolean, max: Int = 3): String {
        val parts = parts(cmd, fa).map { it.phrase }
        if (parts.isEmpty()) return if (fa) "اجرای دستور" else "Run a command"
        val shown = parts.take(max)
        val more = parts.size > max
        return if (fa) {
            (if (shown.size == 1) shown[0] else shown.dropLast(1).joinToString("، ") + " و " + shown.last()) + if (more) " و …" else ""
        } else {
            val l = shown.mapIndexed { i, x -> if (i == 0) x else x.replaceFirstChar { it.lowercase() } }
            (if (l.size == 1) l[0] else l.dropLast(1).joinToString(", ") + " and " + l.last()) + if (more) ", …" else ""
        }
    }

    /** Bullet list for the approval card ("• دانلود ریپو zirnevis"). */
    fun bullets(cmd: String, fa: Boolean, max: Int = 8): List<String> {
        val p = parts(cmd, fa).map { it.phrase }
        return if (p.size <= max) p else p.take(max) + (if (fa) "و ${p.size - max} کار دیگر" else "and ${p.size - max} more")
    }
}

/**
 * The agent loop ends when a turn has no tool calls. Models sometimes answer "Sure — I'll check the repo." and stop:
 * that text announces work, so (once per run, agent mode) the loop continues with a short hidden nudge.
 */
object StopRule {
    /** Content prefix of the hidden system note that is sent to the model as a user nudge (never shown). */
    const val MARKER = "⟳nudge:"
    const val NUDGE = "Continue: do the work you just announced now, using your tools. If the task is actually finished, give the final answer; if you need something from me, ask it."

    private val en = listOf("i'll ", "i will ", "let me ", "let's ", "i'm going to", "i am going to", "now i ", "next, i", "going to check", "i'll start", "starting with", "first, i")
    private val fa = listOf("می‌کنم", "میکنم", "می کنم", "می‌کنیم", "می‌خوانم", "می‌خونم", "می‌بینم", "می‌پردازم", "می‌رم سراغ", "شروع می‌کنم", "بذارید", "اجازه بدید", "صبر کنید", "الان ", "حالا ", "ابتدا ", "اول ")

    fun announcesMoreWork(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t.length > 700) return false
        if (t.endsWith("?") || t.endsWith("؟")) return false
        if (t.endsWith(":") || t.endsWith("…") || t.endsWith("...")) return true
        val last = t.split(Regex("(?<=[.!؛\\n])\\s+")).lastOrNull { it.isNotBlank() }?.lowercase() ?: return false
        val tail = if (last.length < 12) t.takeLast(200).lowercase() else last
        return en.any { tail.contains(it) } || fa.any { tail.contains(it) }
    }

    /** Agent mode, no tool calls in this turn, not nudged yet in this run, and the text announces work. */
    fun shouldNudge(agentMode: Boolean, hasToolCalls: Boolean, alreadyNudged: Boolean, text: String): Boolean =
        agentMode && !hasToolCalls && !alreadyNudged && announcesMoreWork(text)

    fun isNudge(content: String) = content.startsWith(MARKER)
}

/** Crash logs from the uncaught-exception handler; the newest one not seen yet is offered on the next launch. */
object CrashReports {
    data class Entry(val name: String, val modified: Long)
    fun unseen(entries: List<Entry>, seenUpTo: Long): Entry? = entries.filter { it.modified > seenUpTo && it.name.startsWith("crash-") }.maxByOrNull { it.modified }
}

/**
 * The run_command / run_diagnostics confirmation text:
 * "Run (builtin, cwd: .)?\nWhy: <explanation>\nRisk: read_only\n\n<cmd>" (Why/Risk lines optional).
 */
object ConfirmParts {
    data class Cmd(val command: String, val engine: String?, val cwd: String?, val keepRunning: Boolean, val explanation: String? = null, val risk: Risk? = null)

    fun message(engine: String, cwd: String, keep: Boolean, cmd: String, explanation: String?, risk: String?): String = buildString {
        append("Run ($engine, cwd: $cwd${if (keep) ", keep running" else ""})?")
        explanation?.replace(Regex("\\s*\\n\\s*"), " ")?.trim()?.takeIf { it.isNotEmpty() }?.let { append("\nWhy: ").append(it.take(400)) }
        risk?.trim()?.takeIf { it.isNotEmpty() }?.let { append("\nRisk: ").append(it.take(40)) }
        append("\n\n").append(cmd)
    }

    /** "Why: …\n\n" prefix for other confirmations (git push…). */
    fun withWhy(explanation: String?): String = explanation?.replace(Regex("\\s*\\n\\s*"), " ")?.trim()?.takeIf { it.isNotEmpty() }?.let { "Why: ${it.take(400)}\n\n" } ?: ""
    /** Splits a generic confirmation into (explanation, details). */
    fun why(message: String): Pair<String?, String> =
        if (message.startsWith("Why: ")) message.substringBefore("\n\n").removePrefix("Why: ").trim() to message.substringAfter("\n\n", "").trim() else null to message

    fun command(message: String): Cmd? {
        val head = message.substringBefore("\n\n", "")
        val cmd = message.substringAfter("\n\n", "").trim()
        if (head.isEmpty() || cmd.isEmpty()) return null
        val lines = head.lines()
        val inner = Regex("""\(([^)]*)\)""").find(lines.first())?.groupValues?.get(1) ?: ""
        val parts = inner.split(',').map { it.trim() }
        val engine = parts.firstOrNull()?.takeIf { it.isNotEmpty() && !it.startsWith("cwd") }
        val cwd = parts.firstOrNull { it.startsWith("cwd:") }?.removePrefix("cwd:")?.trim()
        val why = lines.firstOrNull { it.startsWith("Why: ") }?.removePrefix("Why: ")?.trim()?.ifEmpty { null }
        val risk = Risk.parse(lines.firstOrNull { it.startsWith("Risk: ") }?.removePrefix("Risk: "))
        return Cmd(cmd, engine, cwd, parts.any { it == "keep running" }, why, risk)
    }
}

object ToolArgs {
    /** The `explanation` argument of a tool call, if the model gave one. */
    fun explanation(argsJson: String?): String? = argsJson?.let {
        runCatching { (kotlinx.serialization.json.Json.parseToJsonElement(it) as? kotlinx.serialization.json.JsonObject)?.get("explanation") }.getOrNull()
    }?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.ifEmpty { null } }
}
