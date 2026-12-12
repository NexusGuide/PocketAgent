package com.pocketagent.app

import com.pocketagent.app.util.*
import org.junit.Assert.*
import org.junit.Test

/** v1.2 part 4: quiet agent-run view — labels, bidi isolation, step limit, run reducer. */
class RunViewTest {
    private val L = Bidi.LRI; private val P = Bidi.PDI

    // ---------------------------------------------------------------- labels

    @Test fun toolLabelsArePlainAndLocalized() {
        assertEquals("خواندن ${L}app.js$P · خطوط ۱۵۰–۲۰۰", StepLabels.tool("read_file", """{"path":"app.js","start_line":150,"end_line":200}""", UiLang.FA))
        assertEquals("Read app.js · lines 150–200", StepLabels.tool("read_file", """{"path":"app.js","start_line":"150","end_line":"200"}""", UiLang.EN))
        assertEquals("جستجو: ${L}orderLines$P", StepLabels.tool("search_code", """{"pattern":"orderLines"}""", UiLang.FA))
        // no raw key=value and no escaped backslashes
        val search = StepLabels.tool("search_code", """{"pattern":"DD\\.","path":"src"}""", UiLang.EN)
        assertEquals("Search: DD\\. in src", search); assertFalse(search.contains("pattern="))
        assertEquals("اجرا: ${L}node --check app.js$P", StepLabels.tool("run_command", """{"cmd":"node --check app.js"}""", UiLang.FA))
        assertEquals("Run: echo \"hi\"", StepLabels.tool("run_command", """{"cmd":"echo \"hi\""}""", UiLang.EN))
        assertEquals("Install: python nodejs-lts", StepLabels.tool("install_package", """{"names":["python","nodejs-lts"]}""", UiLang.EN))
        assertEquals("List src/ui", StepLabels.tool("list_dir", """{"path":"src/ui"}""", UiLang.EN))
        assertEquals("MCP · github: create issue", StepLabels.tool("github__create_issue", "{}", UiLang.EN))
        assertEquals("ساخت فایل ${L}data.js$P", StepLabels.change("write", "data.js", isNew = true, lang = UiLang.FA))
        assertEquals("Edit …/screens/ChatScreen.kt", StepLabels.change("edit", "app/src/main/java/com/pocketagent/app/ui/screens/ChatScreen.kt", false, UiLang.EN))
        assertEquals("در حال خواندن فایل…", StepLabels.action("read_file", UiLang.FA))
        assertEquals("در حال نوشتن فایل…", StepLabels.action("write_file", UiLang.FA))
        assertEquals("اجرای دستور…", StepLabels.action("run_command", UiLang.FA))
        assertEquals("Thinking…", StepLabels.action(null, UiLang.EN))
        assertEquals("۱۹ث", StepLabels.elapsed(19_400, UiLang.FA))
        assertEquals("2m 5s", StepLabels.elapsed(125_000, UiLang.EN))
        assertEquals("۱۲ مرحله", StepLabels.steps(12, UiLang.FA))
        assertEquals("1 step", StepLabels.steps(1, UiLang.EN))
    }

    @Test fun shortModelNames() {
        assertEquals("muse-e-2-405b", ModelNames.short("meta/muse-e-2-405b:free"))
        assertEquals("claude-sonnet-4-5", ModelNames.short("anthropic/claude-sonnet-4-5-20250929"))
        assertEquals("gpt-4o-mini", ModelNames.short("gpt-4o-mini"))
        assertEquals("gemini-2.5-flash", ModelNames.short("models/gemini-2.5-flash"))
        val long = ModelNames.short("org/a-very-long-model-name-that-goes-on-and-on-70b")
        assertTrue(long.length <= 22 && long.contains("…") && long.endsWith("-on-70b"))
    }

    // ---------------------------------------------------------------- bidi

    @Test fun bidiIsolatesLtrRunsInPersian() {
        val t = "تابع loadAll() را صدا بزن."
        val iso = Bidi.isolate(t)
        assertEquals("تابع ${L}loadAll()$P را صدا بزن.", iso.text)
        // trailing sentence punctuation stays outside the run, Persian comma too
        assertEquals("فایل ${L}app.js$P، سپس ${L}npm run build$P.", Bidi.isolate("فایل app.js، سپس npm run build.").text)
        // an unbalanced closing bracket is not part of the run
        assertEquals("(${L}foo$P)", Bidi.isolate("(foo)").text)
        // nothing to isolate
        assertEquals("سلام دنیا ۱۲", Bidi.isolate("سلام دنیا ۱۲").text)
        assertEquals("abc", Bidi.ltrIsolate("abc").removePrefix(L.toString()).removeSuffix(P.toString()))
    }

    @Test fun bidiOffsetMappingKeepsInlineCodeSpans() {
        // "اجرا کن `npm test` حالا" with the code span mapped through the isolation
        val text = "اجرا کن npm test حالا"
        val code = 8 until 16
        val iso = Bidi.isolate(text, listOf(code))
        assertEquals("اجرا کن ${L}npm test$P حالا", iso.text)
        assertEquals("npm test", iso.text.substring(iso.start(code.first), iso.end(code.last + 1)))
        // a span covering the whole text still covers it all
        assertEquals(0, iso.start(0) - 0); assertEquals(iso.text.length, iso.end(text.length))
    }

    // ---------------------------------------------------------------- step limit

    @Test fun stepLimitContinuation() {
        assertEquals(50, StepLimit.parse(StepLimit.marker(50)))
        assertEquals(25, StepLimit.parse("⚠ max steps (25) reached"))   // v1.1 note
        assertNull(StepLimit.parse("⏹ stopped"))
        val run = listOf(RunMsg(2, "assistant", "", hasToolCalls = true), RunMsg(3, "tool", "ok", toolName = "read_file"), RunMsg(4, "system", StepLimit.marker(50)))
        assertTrue(StepLimit.canContinue(run, running = false))
        assertFalse(StepLimit.canContinue(run, running = true))
        // after continuing, new activity follows the marker: no more "continue"
        assertFalse(StepLimit.canContinue(run + RunMsg(5, "assistant", "done"), running = false))
        assertEquals(50, StepLimit.DEFAULT_MAX)
    }

    // ---------------------------------------------------------------- reducer

    private val user = RunMsg(1, "user", "یک فروشگاه بساز", createdAt = 1_000)
    private fun tool(id: Long, name: String, err: Boolean = false, t: Long = 0) = RunMsg(id, "tool", "out", toolName = name, toolArgs = "{}", isError = err, createdAt = t)
    private fun change(id: Long, path: String, st: String, a: Int, r: Int, new: Boolean = false) =
        RunMsg(id, "tool", if (st == "pending") "" else "Edited", toolName = "edit_file", change = ChangeInfo(path, if (new) "write" else "edit", new, a, r), changeStatus = st, createdAt = 1_000 + id * 1000)

    @Test fun runReducerDoneWithAnswerNarrationAndChangedFiles() {
        val msgs = listOf(
            RunMsg(2, "assistant", "حالا app.js را می‌خوانم", hasToolCalls = true, createdAt = 2_000),
            tool(3, "read_file", t = 3_000),
            change(4, "app.js", "accepted", 5, 2),
            change(5, "app.js", "accepted", 1, 0),
            change(6, "data.js", "accepted", 103, 0, new = true),
            change(7, "x.js", "rejected", 3, 3),
            RunMsg(8, "assistant", "تمام شد.", createdAt = 20_000),
        )
        val r = RunSummary.build(user, msgs, running = false)
        assertEquals(RunSummary.State.DONE, r.state)
        assertEquals(8L, r.answerId)
        assertEquals(5, r.toolSteps)
        assertTrue(r.steps.first() is RunSummary.Narration)   // narration goes into the panel
        assertEquals(listOf("app.js", "data.js"), r.changed.map { it.path })
        assertEquals(6, r.changed[0].added); assertEquals(2, r.changed[0].removed); assertEquals(listOf(4L, 5L), r.changed[0].ids)
        assertTrue(r.changed[1].isNew)
        assertFalse((r.steps.filterIsInstance<RunSummary.ToolStep>().first { it.id == 7L }).ok)   // rejected change
        assertEquals(19_000, r.durationMs(99_999))
        assertTrue(r.hasActivity)
    }

    @Test fun runReducerRunningAwaitingAndPlainAnswers() {
        val running = RunSummary.build(user, listOf(RunMsg(2, "assistant", "بررسی…", hasToolCalls = true), tool(3, "list_dir")), running = true)
        assertEquals(RunSummary.State.RUNNING, running.state); assertNull(running.answerId)
        assertEquals(5_000, running.durationMs(6_000))
        val awaiting = RunSummary.build(user, listOf(tool(2, "read_file"), change(3, "a.kt", "pending", 1, 1)), running = true)
        assertEquals(RunSummary.State.AWAITING, awaiting.state)
        assertEquals(listOf(3L), awaiting.pending.map { it.id }); assertEquals(1, awaiting.toolSteps)   // pending diff not in the step list
        val conn = RunSummary.build(user, listOf(RunMsg(2, "tool", "", toolName = "request_connection", changeStatus = "pending")), running = true)
        assertEquals(1, conn.connections.size); assertEquals(RunSummary.State.AWAITING, conn.state)
        // plain Q&A: answer only, no status line
        val plain = RunSummary.build(user, listOf(RunMsg(2, "assistant", "سلام!")), running = false)
        assertEquals(2L, plain.answerId); assertFalse(plain.hasActivity)
        // an assistant text followed by more tool work is narration, not the answer
        val notFinal = RunSummary.build(user, listOf(RunMsg(2, "assistant", "text"), tool(3, "read_file")), running = false)
        assertNull(notFinal.answerId)
    }

    @Test fun runReducerStopFailMaxStepsAndContinue() {
        val stopped = RunSummary.build(user, listOf(tool(2, "read_file"), RunMsg(3, "system", "⏹ stopped")), running = false)
        assertEquals(RunSummary.State.STOPPED, stopped.state)
        val failed = RunSummary.build(user, listOf(tool(2, "read_file"), RunMsg(3, "system", "⚠ HTTP 401", isError = true)), running = false)
        assertEquals(RunSummary.State.FAILED, failed.state); assertEquals("HTTP 401", failed.error)
        val limit = listOf(tool(2, "read_file"), RunMsg(3, "system", StepLimit.marker(50)))
        val max = RunSummary.build(user, limit, running = false)
        assertEquals(RunSummary.State.MAX_STEPS, max.state); assertEquals(50, max.maxSteps)
        // continued after the limit and finished: done, the old marker no longer counts
        val cont = RunSummary.build(user, limit + tool(4, "edit_file") + RunMsg(5, "assistant", "ok"), running = false)
        assertEquals(RunSummary.State.DONE, cont.state); assertEquals(5L, cont.answerId)
        // other system notes (checkpoint restored, resumed) are shown under the run
        val notes = RunSummary.build(user, listOf(RunMsg(2, "system", "↻ resumed after the app was closed (step 3)"), tool(3, "read_file")), running = true)
        assertEquals(1, notes.notes.size)
    }

    @Test fun timelineSegments() {
        val all = listOf(RunMsg(1, "system", "⏪ restored"), RunMsg(2, "user", "a"), RunMsg(3, "assistant", "b"), RunMsg(4, "user", "c"))
        val seg = ChatTimeline.segments(all)
        assertEquals(5, seg.size)
        assertTrue(seg[0] is ChatTimeline.Run && (seg[0] as ChatTimeline.Run).user == null)
        assertTrue(seg[1] is ChatTimeline.User)
        assertEquals(listOf(3L), (seg[2] as ChatTimeline.Run).msgs.map { it.id })
        // the trailing user message gets an (empty) run for the live status line
        assertTrue(seg[4] is ChatTimeline.Run && (seg[4] as ChatTimeline.Run).msgs.isEmpty())
        assertNotEquals(seg[2].key, seg[4].key)
    }
}
