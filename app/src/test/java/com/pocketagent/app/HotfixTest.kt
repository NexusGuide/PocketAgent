package com.pocketagent.app

import com.pocketagent.app.util.*
import org.junit.Assert.*
import org.junit.Test

/** v1.2 part-4 hotfix after the first device test (Xiaomi HyperOS). */
class HotfixTest {
    private val zirnevis = "git clone --depth 50 https://github.com/NexusGuide/zirnevis.git zirnevis-review 2>&1 | head -n 100; echo EXIT:\$?; " +
        "du -sh zirnevis-review 2>/dev/null; ls -la zirnevis-review | head -n 100"

    @Test fun backgroundTipHidesWhenGrantedOrDismissed() {
        // Xiaomi: battery exemption is readable, autostart is not
        assertTrue(BgTip.shouldShow(dismissed = false, batteryOk = false, needsAutostart = true, autostartDone = false))
        assertEquals(BgTip.Action.BATTERY, BgTip.next(false, true, false))
        assertEquals(BgTip.Action.AUTOSTART, BgTip.next(true, true, false))
        assertTrue(BgTip.shouldShow(false, true, true, false))
        // back from the autostart page → done → hidden
        val done = BgTip.autostartDoneAfterResume(openedAutostartPage = true, autostartDone = false)
        assertTrue(done)
        assertFalse(BgTip.shouldShow(false, true, true, done))
        assertFalse(BgTip.autostartDoneAfterResume(false, false))
        // other phones: only the battery exemption matters
        assertFalse(BgTip.shouldShow(false, true, needsAutostart = false, autostartDone = false))
        // × hides it for good
        assertFalse(BgTip.shouldShow(true, false, true, false))
    }

    @Test fun commandExplainerInPlainPersian() {
        assertEquals("دانلود ریپو zirnevis، دیدن اندازهٔ فایل‌ها و فهرست فایل‌ها", CommandSummary.describe(zirnevis, fa = true))
        assertEquals("Download the zirnevis repo, check sizes and list files", CommandSummary.describe(zirnevis, fa = false))
        assertEquals(6, CommandSummary.segments(zirnevis).size)
        assertTrue(CommandSummary.segments(zirnevis)[1].second)    // head is piped
        assertEquals(setOf(Risk.NETWORK, Risk.CHANGES_FILES), CommandSummary.risks(CommandSummary.parts(zirnevis, true)))
        assertFalse(CommandSummary.isReadOnly(zirnevis))
        // the second command from the device test: everything only reads → read-only
        val look = "cd zirnevis-review && git log --oneline -15; echo ===BRANCH===; git branch -a; echo ===STATUS===; git status; " +
            "echo ===SIZES===; wc -l *.js *.css index.html 2>/dev/null | sort -n; echo ===PKG===; cat package.json; echo ===BOTPKG===; cat bot/package.json"
        assertEquals(listOf("دیدن تاریخچهٔ تغییرات", "دیدن شاخه‌ها", "دیدن وضعیت تغییرات", "شمردن خطوط", "خواندن فایل package.json"), CommandSummary.bullets(look, true))
        assertTrue(CommandSummary.isReadOnly(look))
        val loop = "for f in .github/workflows/*.yml; do echo \"---\$f\"; cat \"\$f\"; done; grep -rn \"api_key\" . | grep -v node_modules"
        assertEquals(listOf("خواندن فایل‌ها", "جستجو در فایل‌ها", "فیلتر کردن نتیجه"), CommandSummary.bullets(loop, true))
        assertTrue(CommandSummary.isReadOnly(loop))
        assertEquals(setOf(Risk.DELETES), CommandSummary.risks(CommandSummary.parts("rm -rf build", true)))
        assertEquals("حذف build", CommandSummary.describe("rm -rf build", true))
        assertFalse(CommandSummary.isReadOnly("echo hi > notes.txt"))
        assertFalse(CommandSummary.isReadOnly("ls | tee files.txt"))
        assertTrue(CommandSummary.isReadOnly("ls -la 2>&1 | head -n 20"))
        assertFalse(CommandSummary.isReadOnly("some-unknown-tool --fix"))
        assertEquals("نصب پکیج‌ها و اجرای تست‌ها", CommandSummary.describe("cd app && npm install && npm test", true))
        assertEquals("اجرای دستور", CommandSummary.describe("echo hi", true))
        assertEquals(listOf("echo 'a;b|c'" to false), CommandSummary.segments("echo 'a;b|c'"))
        assertEquals(Risk.READ_ONLY, Risk.parse("read-only")); assertEquals(Risk.DELETES, Risk.parse("deletes")); assertNull(Risk.parse("??"))
        assertEquals("Clone it to look at the code.", ToolArgs.explanation("{\"path\":\"a\",\"explanation\":\" Clone it to look at the code. \"}"))
        assertNull(ToolArgs.explanation("{\"path\":\"a\"}"))
    }

    @Test fun confirmMessageIsParsedIntoParts() {
        val p = ConfirmParts.command("Run (builtin, cwd: .)?\n\n$zirnevis")!!
        assertEquals(zirnevis, p.command); assertEquals("builtin", p.engine); assertEquals(".", p.cwd); assertFalse(p.keepRunning)
        val k = ConfirmParts.command("Run (termux, cwd: web, keep running)?\n\nnpm run dev")!!
        assertEquals("termux", k.engine); assertEquals("web", k.cwd); assertTrue(k.keepRunning)
        assertNull(ConfirmParts.command("Push branch 'x'?"))
        val m = ConfirmParts.message("builtin", ".", false, "git log -5", "دیدن ۵ تغییر آخر\nبرای فهمیدن وضعیت پروژه", "read_only")
        val e = ConfirmParts.command(m)!!
        assertEquals("git log -5", e.command); assertEquals("دیدن ۵ تغییر آخر برای فهمیدن وضعیت پروژه", e.explanation); assertEquals(Risk.READ_ONLY, e.risk)
        assertEquals("Send the fix to GitHub" to "Push branch 'x'?", ConfirmParts.why(ConfirmParts.withWhy("Send the fix to GitHub") + "Push branch 'x'?"))
        assertEquals(null to "Push?", ConfirmParts.why("Push?"))
    }

    @Test fun stopRuleNudgesOnlyAnnouncements() {
        assertTrue(StopRule.announcesMoreWork("حتماً — ریپوی zirnevis رو بررسی می‌کنم."))
        assertTrue(StopRule.announcesMoreWork("Sure! Let me look at the repository."))
        assertTrue(StopRule.announcesMoreWork("I'll clone it and check the files:"))
        assertFalse(StopRule.announcesMoreWork("Done. I added the login page and all tests pass."))
        assertFalse(StopRule.announcesMoreWork("کدام ریپو را بررسی کنم؟"))
        assertFalse(StopRule.announcesMoreWork("تغییرات انجام شد و تست‌ها پاس شدند."))
        assertFalse(StopRule.announcesMoreWork("x".repeat(800) + " I'll"))   // long final answers are not nudged
        assertTrue(StopRule.shouldNudge(agentMode = true, hasToolCalls = false, alreadyNudged = false, text = "Let me check."))
        assertFalse(StopRule.shouldNudge(true, false, alreadyNudged = true, text = "Let me check."))
        assertFalse(StopRule.shouldNudge(agentMode = false, hasToolCalls = false, alreadyNudged = false, text = "Let me check."))
        // the hidden nudge never shows in the run view
        val run = listOf(RunMsg(2, "assistant", "حتماً، بررسی می‌کنم."), RunMsg(3, "system", StopRule.MARKER + StopRule.NUDGE),
            RunMsg(4, "assistant", "", hasToolCalls = true), RunMsg(5, "tool", "ok", toolName = "github_read_repo", toolArgs = "{\"repo\":\"zirnevis\"}"),
            RunMsg(6, "assistant", "ریپو را خواندم: …"))
        val sum = RunSummary.build(RunMsg(1, "user", "ریپوی zirnevis رو بررسی کن"), run, running = false)
        assertTrue(sum.notes.isEmpty())
        assertEquals(6L, sum.answerId)
        assertEquals("خواندن ریپو ${Bidi.LRI}zirnevis${Bidi.PDI}", StepLabels.tool("github_read_repo", "{\"repo\":\"zirnevis\"}", UiLang.FA))
    }

    @Test fun persianRunLineStrings() {
        assertEquals("در حال فکر کردن…", StepLabels.action(null, UiLang.FA))
        assertEquals("در حال خواندن وب…", StepLabels.action("fetch_url", UiLang.FA))
        assertEquals("اجرای دستور…", StepLabels.action("run_command", UiLang.FA))
        assertEquals("۹ث", StepLabels.elapsed(9_000, UiLang.FA))
        assertEquals("۱ مرحله", StepLabels.steps(1, UiLang.FA))
        assertEquals("خواندن صفحه ${Bidi.LRI}github.com${Bidi.PDI}", StepLabels.tool("fetch_url", "{\"url\":\"https://github.com/NexusGuide/zirnevis\"}", UiLang.FA))
        // the command that was on screen when the app closed renders without throwing
        val args = "{\"cmd\":" + kotlinx.serialization.json.JsonPrimitive(zirnevis) + ",\"cwd\":\".\"}"
        assertTrue(StepLabels.tool("run_command", args, UiLang.FA).startsWith("اجرا: "))
        assertNotNull(CommandDisplay.fromToolArgs("run_command", args))
        TerminalResult.parse("exit code: 0\n--- stdout ---\nCloning into 'zirnevis-review'...\nEXIT:0\n12M\tzirnevis-review\n")
    }

    @Test fun newestUnseenCrashIsOffered() {
        val l = listOf(CrashReports.Entry("crash-1.txt", 100), CrashReports.Entry("nonfatal-2.txt", 300), CrashReports.Entry("crash-3.txt", 200))
        assertEquals("crash-3.txt", CrashReports.unseen(l, 0)?.name)
        assertNull(CrashReports.unseen(l, 200))
    }
}
