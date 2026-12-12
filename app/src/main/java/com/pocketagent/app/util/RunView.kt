package com.pocketagent.app.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Pure logic of the "quiet" agent-run view in chat (unit-tested in RunViewTest):
// one live status line per run, a step panel, compact approvals and a changed-files summary.

enum class UiLang { FA, EN; companion object { fun of(tag: String?) = if (tag?.startsWith("fa") == true) FA else EN } }

/** Human labels for tool steps and live actions. LTR parts (paths, commands) are bidi-isolated in Persian. */
object StepLabels {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun args(a: String?): JsonObject? = a?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
    private fun JsonObject?.s(k: String) = (this?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject?.list(k: String): List<String> = when (val v = this?.get(k)) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> v.contentOrNull?.split(Regex("[\\s,]+")) ?: emptyList()
        else -> emptyList()
    }.filter { it.isNotBlank() }

    /** Last two segments of a long path ("…/src/app.js"). */
    fun shortPath(p: String, max: Int = 32): String {
        val t = p.trim().removePrefix("./")
        if (t.length <= max) return t
        val parts = t.split('/').filter { it.isNotEmpty() }
        return if (parts.size <= 2) "…" + t.takeLast(max - 1) else "…/" + parts.takeLast(2).joinToString("/")
    }

    private fun num(n: String, lang: UiLang) = if (lang == UiLang.FA) Bidi.persianDigits(n) else n
    private fun ltr(s: String, lang: UiLang) = if (lang == UiLang.FA) Bidi.ltrIsolate(s) else s
    private fun one(s: String, max: Int = 48) = s.lineSequence().first().trim().let { if (it.length > max) it.take(max - 1) + "…" else it }

    /** One-line label of a finished/running tool step: "خواندن app.js · خطوط ۱۵۰–۲۰۰", "Run: node --check app.js"… */
    fun tool(name: String?, argsJson: String?, lang: UiLang, done: Boolean = false): String {
        val a = args(argsJson)
        val fa = lang == UiLang.FA
        // v1.4 batch 2: a skill the agent saved (with or without a card) reads as a quiet note in the step list
        if (done && (name == "skill_create" || name == "skill_patch")) {
            val n = a.s("name") ?: ""
            return if (name == "skill_create") (if (fa) "مهارت «${ltr(n, lang)}» ذخیره شد" else "Skill “$n” saved")
                else (if (fa) "مهارت «${ltr(n, lang)}» به‌روز شد" else "Skill “$n” updated")
        }
        fun p(k: String = "path") = a.s(k)?.let { ltr(shortPath(it), lang) }
        return when (name) {
            "read_file" -> {
                val st = a.s("start_line"); val en = a.s("end_line")
                val range = if (st != null || en != null) (if (fa) " · خطوط " else " · lines ") + num(st ?: "1", lang) + "–" + (en?.let { num(it, lang) } ?: "…") else ""
                (if (fa) "خواندن " else "Read ") + (p() ?: "?") + range
            }
            "list_dir" -> (if (fa) "فهرست " else "List ") + (p() ?: ltr(".", lang))
            "search_code" -> (if (fa) "جستجو: " else "Search: ") + ltr(one(CommandDisplay.clean(a.s("pattern") ?: a.s("query") ?: "")), lang) +
                (a.s("path")?.let { (if (fa) " در " else " in ") + ltr(shortPath(it), lang) } ?: "")
            "codebase_search" -> (if (fa) "جستجوی معنایی: " else "Find: ") + one(a.s("query") ?: "")
            "run_command" -> (if (fa) "اجرا: " else "Run: ") + ltr(one(CommandDisplay.fromToolArgs(name, argsJson) ?: "", 60), lang)
            "run_diagnostics" -> if (fa) "بررسی خطاها" else "Check for errors"
            "install_package" -> (if (fa) "نصب بسته: " else "Install: ") + ltr(a.list("names").joinToString(" "), lang)
            "stop_process" -> (if (fa) "توقف فرایند " else "Stop process ") + ltr(a.s("id") ?: "", lang)
            "write_file" -> (if (fa) "نوشتن " else "Write ") + (p() ?: "?")
            "edit_file" -> (if (fa) "ویرایش " else "Edit ") + (p() ?: "?")
            "delete_file" -> (if (fa) "حذف " else "Delete ") + (p() ?: "?")
            "fetch_url" -> (if (fa) "خواندن صفحه " else "Open ") + ltr(host(a.s("url")), lang)
            "github_read_repo" -> (if (fa) "خواندن ریپو " else "Read repo ") + ltr(listOfNotNull(a.s("repo"), a.s("path")).joinToString(" · ").ifEmpty { "origin" }, lang)
            "http_request" -> (if (fa) "درخواست " else "Request ") + ltr(((a.s("method") ?: "GET").uppercase() + " " + host(a.s("url"))), lang)
            "git_status" -> ltr("git status", lang)
            "git_diff" -> ltr("git diff", lang)
            "git_commit" -> (if (fa) "کامیت: " else "Commit: ") + one(a.s("message") ?: "")
            "git_push" -> ltr("git push", lang)
            "git_pull" -> ltr("git pull", lang)
            "git_setup" -> if (fa) "تنظیم گیت" else "Git setup"
            "github_create_branch" -> (if (fa) "شاخهٔ جدید " else "New branch ") + ltr(a.s("name") ?: "", lang)
            "github_create_pr" -> (if (fa) "ساخت PR: " else "Open PR: ") + one(a.s("title") ?: "")
            "github_list_issues" -> if (fa) "فهرست ایشوها" else "List issues"
            "github_read_issue" -> (if (fa) "خواندن ایشو " else "Read issue ") + ltr("#" + (a.s("number") ?: "?"), lang)
            "spawn_subagent" -> (if (fa) "زیرایجنت: " else "Sub-agent: ") + one(a.s("task") ?: "")
            "load_skill" -> (if (fa) "مهارت: " else "Skill: ") + (a.s("name") ?: "")
            "memory_read" -> if (fa) "خواندن حافظه" else "Read memory"
            "memory_write" -> if (fa) "ذخیره در حافظه" else "Save to memory"
            "skill_create" -> (if (fa) "ذخیرهٔ مهارت " else "Save skill ") + ltr(a.s("name") ?: "", lang)
            "skill_patch" -> (if (fa) "به‌روزرسانی مهارت " else "Update skill ") + ltr(a.s("name") ?: "", lang)
            "session_search" -> (if (fa) "جستجو در گفتگوهای قبلی: " else "Search past chats: ") + one(a.s("query") ?: "")
            "request_connection" -> if (fa) "درخواست اتصال" else "Connection request"
            "ask_user" -> (if (fa) "پرسش: " else "Question: ") + one(a.s("question") ?: "")
            "todo_write" -> if (fa) "به‌روزرسانی فهرست کارها" else "Update to-dos"
            "report_finding" -> (if (fa) "یافتهٔ بازبینی: " else "Review finding: ") + one(a.s("title") ?: "")
            "schedule_task" -> if (fa) "زمان‌بندی یک کار" else "Schedule a task"
            null, "" -> if (fa) "مرحله" else "Step"
            else -> if (name.contains("__")) "MCP · " + name.substringBefore("__") + ": " + name.substringAfter("__").replace('_', ' ') else name.removePrefix("🤖 ").replace('_', ' ')
        }
    }

    /** Label of a file change step: "ساخت فایل data.js", "Edit app.js"… */
    fun change(kind: String, path: String, isNew: Boolean, lang: UiLang): String {
        val fa = lang == UiLang.FA
        val f = ltr(shortPath(path), lang)
        return when {
            kind == "delete" -> (if (fa) "حذف " else "Delete ") + f
            kind == "write" && isNew -> (if (fa) "ساخت فایل " else "Create ") + f
            kind == "write" -> (if (fa) "بازنویسی " else "Rewrite ") + f
            else -> (if (fa) "ویرایش " else "Edit ") + f
        }
    }

    private fun host(url: String?): String = url?.substringAfter("://")?.substringBefore('/')?.ifBlank { null } ?: (url ?: "")

    /** Live action for the collapsed status line, from AgentManager's status ("thinking", a tool name…). */
    fun action(status: String?, lang: UiLang): String {
        val fa = lang == UiLang.FA
        return when (status) {
            null, "", "thinking", "context", "checkpoint" -> if (fa) "در حال فکر کردن…" else "Thinking…"
            "read_file", "list_dir" -> if (fa) "در حال خواندن فایل…" else "Reading a file…"
            "write_file" -> if (fa) "در حال نوشتن فایل…" else "Writing a file…"
            "edit_file" -> if (fa) "در حال ویرایش فایل…" else "Editing a file…"
            "delete_file" -> if (fa) "در حال حذف فایل…" else "Deleting a file…"
            "search_code", "codebase_search" -> if (fa) "در حال جستجو در کد…" else "Searching the code…"
            "run_command" -> if (fa) "اجرای دستور…" else "Running a command…"
            "run_diagnostics" -> if (fa) "در حال بررسی خطاها…" else "Checking for errors…"
            "install_package" -> if (fa) "در حال نصب بسته…" else "Installing packages…"
            "fetch_url", "http_request" -> if (fa) "در حال خواندن وب…" else "Reading the web…"
            "github_read_repo" -> if (fa) "در حال خواندن ریپو…" else "Reading the repository…"
            "awaiting_approval" -> if (fa) "منتظر تأیید شما…" else "Waiting for your approval…"
            "awaiting_connection" -> if (fa) "منتظر اتصال…" else "Waiting for a connection…"
            "awaiting_answer", "ask_user" -> if (fa) "منتظر پاسخ شما…" else "Waiting for your answer…"
            "todo_write" -> if (fa) "در حال برنامه‌ریزی…" else "Planning…"
            "report_finding" -> if (fa) "در حال بازبینی…" else "Reviewing…"
            "schedule_task" -> if (fa) "در حال زمان‌بندی…" else "Scheduling…"
            "subagents", "spawn_subagent" -> if (fa) "زیرایجنت‌ها در حال کارند…" else "Sub-agents working…"
            "compacting" -> if (fa) "در حال خلاصه‌سازی گفتگو…" else "Compacting the chat…"
            "waiting_network" -> if (fa) "منتظر اتصال اینترنت…" else "Waiting for connection…"
            "retrying" -> if (fa) "اتصال قطع شد — دوباره تلاش می‌کنم…" else "Connection dropped — retrying…"
            // v1.4 batch 3: automatic retry of a failed model call, with the attempt number ("retrying:2")
            else -> if (status.startsWith("retrying:")) retryLabel(status.removePrefix("retrying:").toIntOrNull() ?: 1, fa) else null
        } ?: when {
            status!!.startsWith("git_") || status.startsWith("github_") -> if (fa) "کار با گیت…" else "Working with git…"
            status.startsWith("memory_") || status == "load_skill" -> if (fa) "در حال آماده‌سازی…" else "Preparing…"
            else -> if (fa) "در حال کار…" else "Working…"
        }
    }

    /** v1.4 batch 3: «تلاش دوباره… ۲» / "Retrying… 2" while a failed model call is retried. */
    fun retryLabel(attempt: Int, fa: Boolean): String = if (fa) "تلاش دوباره… " + Bidi.persianDigits(attempt.toString()) else "Retrying… $attempt"

    /** "۱۹ث", "۲د ۵ث" / "19s", "2m 5s", "1h 3m". */
    fun elapsed(ms: Long, lang: UiLang): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val fa = lang == UiLang.FA
        val (h, m, sec) = Triple(s / 3600, (s % 3600) / 60, s % 60)
        val txt = when {
            h > 0 -> if (fa) "${h}س ${m}د" else "${h}h ${m}m"
            m > 0 -> if (fa) (if (sec > 0) "${m}د ${sec}ث" else "${m}د") else (if (sec > 0) "${m}m ${sec}s" else "${m}m")
            else -> if (fa) "${sec}ث" else "${sec}s"
        }
        return if (fa) Bidi.persianDigits(txt) else txt
    }

    /** "N مرحله" / "N steps". */
    fun steps(n: Int, lang: UiLang) = if (lang == UiLang.FA) Bidi.persianDigits(n.toString()) + " مرحله" else if (n == 1) "1 step" else "$n steps"
}

/** Readable short model name for the composer chip ("meta/muse-e-2-405b:free" → "muse-e-2-405b"). */
object ModelNames {
    private val dateSuffix = Regex("-(20\\d{6}|20\\d{2}-\\d{2}-\\d{2}|\\d{4})$")
    fun short(model: String, max: Int = 22): String {
        var m = model.trim().substringAfterLast('/')
        m = m.substringBefore(':').removePrefix("models/")
        m = m.replace(dateSuffix, "").removeSuffix("-latest").removeSuffix("-preview")
        if (m.isBlank()) m = model.trim()
        return if (m.length <= max) m else m.take(max - 8) + "…" + m.takeLast(7)
    }
}

/** max-steps marker note and when the run can be continued. */
object StepLimit {
    const val PREFIX = "⏸ max_steps:"
    const val DEFAULT_MAX = 50
    fun marker(n: Int) = "$PREFIX$n"
    fun parse(content: String): Int? = if (content.startsWith(PREFIX)) content.removePrefix(PREFIX).trim().toIntOrNull()
        else Regex("^⚠ max steps \\((\\d+)\\) reached").find(content)?.groupValues?.get(1)?.toIntOrNull()   // v1.1 notes

    /** "Continue" is offered when the run's last note is the step limit and nothing runs. */
    fun canContinue(run: List<RunMsg>, running: Boolean): Boolean =
        !running && run.lastOrNull { it.role != "tool" }?.let { it.role == "system" && parse(it.content) != null } == true
}

/** A chat message as the run reducer sees it (mapped from MessageEntity by the UI). */
data class RunMsg(
    val id: Long, val role: String, val content: String,
    val toolName: String? = null, val toolArgs: String? = null,
    val hasToolCalls: Boolean = false, val isError: Boolean = false,
    val change: ChangeInfo? = null, val changeStatus: String? = null,
    val createdAt: Long = 0,
)

data class ChangeInfo(val path: String, val kind: String, val isNew: Boolean, val added: Int, val removed: Int)

/** Chat timeline: user messages, each followed by the agent's run for it. */
/**
 * v1.3.2: the persistent "working" row at the bottom of a chat. Driven only by the run state (the chat is running), never by
 * the type of the last message, so it stays visible after streamed text, between turns and during tool calls that have not
 * produced a card yet. Pure; unit-tested.
 */
object WorkingRow {
    fun visible(isRunning: Boolean): Boolean = isRunning

    /** Step label: known tools get their own wording; any other tool → "Running tool: <name>…". */
    fun label(status: String?, lang: UiLang): String {
        val a = StepLabels.action(status, lang)
        val generic = StepLabels.action("\u0000unknown", lang)
        val name = status?.removePrefix("🤖 ")?.trim().orEmpty()
        return if (a == generic && name.isNotEmpty()) (if (lang == UiLang.FA) "در حال اجرای ابزار: $name…" else "Running tool: $name…") else a
    }

    fun text(status: String?, lang: UiLang, elapsedMs: Long): String = label(status, lang) + " · " + StepLabels.elapsed(elapsedMs, lang)

    /** Index of the last list item (the row the list scrolls to): segments + the working row, or the empty-state item. */
    fun lastIndex(segments: Int, isRunning: Boolean, emptyState: Boolean): Int =
        (if (emptyState) 1 else 0) + segments + (if (visible(isRunning)) 1 else 0) - 1
}

object ChatTimeline {
    sealed class Seg { abstract val key: Any }
    data class User(val msg: RunMsg) : Seg() { override val key: Any get() = msg.id }
    /** [user] null = messages before the first user message (e.g. a restored-checkpoint note). */
    data class Run(val user: RunMsg?, val msgs: List<RunMsg>) : Seg() { override val key: Any get() = "run-" + (user?.id ?: msgs.firstOrNull()?.id ?: 0) }

    fun segments(all: List<RunMsg>): List<Seg> {
        val out = ArrayList<Seg>()
        var user: RunMsg? = null
        var cur = ArrayList<RunMsg>()
        fun flush() { if (cur.isNotEmpty() || user != null) out += Run(user, cur); cur = ArrayList() }
        for (m in all) {
            if (m.role == "user") { flush(); out += User(m); user = m } else cur += m
        }
        if (cur.isNotEmpty()) out += Run(user, cur)
        else if (user != null && out.lastOrNull() is User) out += Run(user, emptyList())
        return out
    }
}

/** The reduced state of one run. */
data class RunSummary(
    val state: State,
    val steps: List<Step>,
    /** id of the assistant message shown as the run's answer (outside the panel) */
    val answerId: Long?,
    val pending: List<RunMsg>,
    val connections: List<RunMsg>,
    val changed: List<FileTotal>,
    val toolSteps: Int,
    val startedAt: Long,
    val endedAt: Long,
    val error: String?,
    val maxSteps: Int?,
    /** other system notes shown under the run (checkpoint restored…) */
    val notes: List<RunMsg>,
    /** v1.4: ask_user cards still waiting for the user's answer */
    val questions: List<RunMsg> = emptyList(),
    /** v1.4: the run updated the to-do list (todo_write) — the progress card is pinned to it */
    val hasTodos: Boolean = false,
    /** v1.4: ask_user questions of this run that were answered / expired / cancelled (one compact line each) */
    val asked: List<RunMsg> = emptyList(),
    /** v1.4 batch 2: plan files this (Plan-mode) run saved — the plan card with «Build plan» (relative paths) */
    val plans: List<String> = emptyList(),
    /** v1.4 batch 3: review sessions this run produced (the findings card) */
    val reviews: List<String> = emptyList(),
    /** v1.4 batch 3: a resolve-PR-comments run ended → the diff + push card */
    val prPushes: List<com.pocketagent.app.git.PrComments.Target> = emptyList(),
    /** v1.4 batch 3: findings the review run reported (one quiet count instead of a step row each) */
    val findingsReported: Int = 0,
) {
    enum class State { RUNNING, AWAITING, DONE, STOPPED, FAILED, MAX_STEPS }
    sealed class Step { abstract val id: Long }
    data class Narration(override val id: Long, val text: String) : Step()
    data class ToolStep(override val id: Long, val msg: RunMsg, val ok: Boolean, val running: Boolean = false) : Step()
    data class FileTotal(val path: String, val added: Int, val removed: Int, val kind: String, val isNew: Boolean, val ids: List<Long>)

    /** Whether the collapsed status line is shown at all (plain Q&A answers have no steps). */
    val hasActivity get() = toolSteps > 0 || state == State.RUNNING || state == State.AWAITING || state == State.MAX_STEPS || steps.isNotEmpty()

    fun durationMs(now: Long) = ((if (state == State.RUNNING || state == State.AWAITING) now else endedAt) - startedAt).coerceAtLeast(0)

    companion object {
        /**
         * Reduces a run's messages. [running]: the agent is still working on this run (only ever the last run).
         * The answer is the last assistant text without tool calls when the run is over; all other assistant text is narration.
         */
        fun build(user: RunMsg?, msgs: List<RunMsg>, running: Boolean): RunSummary {
            val steps = ArrayList<Step>()
            val pending = ArrayList<RunMsg>(); val conns = ArrayList<RunMsg>(); val notes = ArrayList<RunMsg>(); val questions = ArrayList<RunMsg>(); val asked = ArrayList<RunMsg>()
            val plans = ArrayList<String>()
            val reviews = ArrayList<String>(); val prPushes = ArrayList<com.pocketagent.app.git.PrComments.Target>()
            var findings = 0
            var hasTodos = false
            val totals = LinkedHashMap<String, FileTotal>()
            var error: String? = null; var stopped = false; var max: Int? = null; var tools = 0
            val answer = if (running) null else msgs.lastOrNull { it.role == "assistant" && it.content.isNotBlank() && !it.hasToolCalls }
                ?.takeIf { a -> msgs.none { it.id > a.id && (it.role == "assistant" || it.role == "tool") } }
            for (m in msgs) when (m.role) {
                "assistant" -> if (m.id != answer?.id && m.content.isNotBlank()) steps += Narration(m.id, m.content.trim())
                "tool" -> {
                    if (m.toolName == "request_connection" && m.changeStatus == "pending") { conns += m; continue }
                    // v1.4: the to-do list has its own card (no step row per update); a waiting question is a card, not a step
                    if (m.toolName == "todo_write") { if (!m.isError) hasTodos = true; continue }
                    // v1.4 batch 3: findings are shown on the review card, not as one step row each
                    if (m.toolName == com.pocketagent.app.agent.Review.TOOL) { if (!m.isError) findings++; continue }
                    if (m.toolName == "ask_user") { if (m.changeStatus == "pending") questions += m else asked += m; continue }
                    if (m.change != null && m.changeStatus == "pending") { pending += m; continue }
                    tools++
                    steps += ToolStep(m.id, m, ok = !m.isError && m.changeStatus != "rejected")
                    if (m.change != null && m.changeStatus == "accepted") {
                        val c = m.change; val prev = totals[c.path]
                        totals[c.path] = if (prev == null) FileTotal(c.path, c.added, c.removed, c.kind, c.isNew, listOf(m.id))
                            else prev.copy(added = prev.added + c.added, removed = prev.removed + c.removed, kind = if (c.kind == "delete") "delete" else prev.kind, ids = prev.ids + m.id)
                    }
                }
                "system" -> {
                    val lim = StepLimit.parse(m.content)
                    when {
                        StopRule.isNudge(m.content) -> {}   // hidden "continue" nudge sent to the model
                        com.pocketagent.app.agent.Plans.parseNote(m.content) != null -> plans += com.pocketagent.app.agent.Plans.parseNote(m.content)!!
                        com.pocketagent.app.agent.Review.parseNote(m.content) != null -> reviews += com.pocketagent.app.agent.Review.parseNote(m.content)!!
                        com.pocketagent.app.git.PrComments.parseNote(m.content) != null -> prPushes += com.pocketagent.app.git.PrComments.parseNote(m.content)!!
                        lim != null -> max = lim
                        m.content.startsWith("⏹") -> stopped = true
                        m.isError -> error = m.content.removePrefix("⚠").trim()
                        m.content.startsWith("🗜") -> steps += Narration(m.id, m.content)
                        else -> notes += m
                    }
                }
            }
            // a later continuation clears an earlier limit / error / stop
            val lastNote = msgs.lastOrNull { it.role == "system" && (StepLimit.parse(it.content) != null || it.content.startsWith("⏹") || it.isError) }
            val activityAfter = lastNote != null && msgs.any { it.id > lastNote.id && (it.role == "assistant" || it.role == "tool") }
            if (activityAfter) { max = null; stopped = false; error = null }
            val state = when {
                running && (pending.isNotEmpty() || conns.isNotEmpty() || questions.isNotEmpty()) -> State.AWAITING
                running -> State.RUNNING
                max != null && lastNote != null && StepLimit.parse(lastNote.content) != null -> State.MAX_STEPS
                stopped -> State.STOPPED
                error != null -> State.FAILED
                else -> State.DONE
            }
            val start = user?.createdAt ?: msgs.firstOrNull()?.createdAt ?: 0
            val end = msgs.lastOrNull()?.createdAt ?: start
            return RunSummary(state, steps, answer?.id, pending, conns, totals.values.toList(), tools, start, end, error, max, notes, questions, hasTodos, asked, plans.distinct(), reviews.distinct(), prPushes.distinct(), findings)
        }
    }
}
