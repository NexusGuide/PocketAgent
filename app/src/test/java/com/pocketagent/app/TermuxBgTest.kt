package com.pocketagent.app

import com.pocketagent.app.agent.ActiveTask
import com.pocketagent.app.agent.ActiveTaskStore
import com.pocketagent.app.agent.TaskResume
import com.pocketagent.app.exec.*
import com.pocketagent.app.llm.ToolCall
import com.pocketagent.app.service.NotifText
import com.pocketagent.app.termux.CmdResult
import com.pocketagent.app.termux.TermuxIssue
import com.pocketagent.app.termux.TermuxIssues
import com.pocketagent.app.util.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v1.2 part 4: Termux tools, terminal cards, background resume, notifications. */
class TermuxBgTest {

    // ---------------------------------------------------------------- ANSI

    @Test fun ansiColors256TrueColorAndBackground() {
        val s = Ansi.parse("\u001B[38;5;196mred\u001B[0m \u001B[48;2;10;20;30mbg\u001B[0m \u001B[4;3mu\u001B[24;23m n \u001B[41mx\u001B[49m")
        val red = s.first { it.text == "red" }
        assertNull(red.fg); assertEquals(0xFF0000, red.fgRgb)
        val bg = s.first { it.text == "bg" }
        assertEquals((10 shl 16) or (20 shl 8) or 30, bg.bgRgb)
        val u = s.first { it.text == "u" }
        assertTrue(u.underline && u.italic)
        assertFalse(s.first { it.text == " n " }.underline)
        assertEquals(1, s.first { it.text == "x" }.bg)
        assertEquals(0x080808, Ansi.xterm256(232))
    }

    @Test fun ansiDropsOscAndCursorSequencesAndHandlesCarriageReturns() {
        assertEquals("title gone", Ansi.strip("\u001B]0;my title\u0007title gone"))
        assertEquals("ab", Ansi.strip("a\u001B[2Kb\u001B(B"))
        // progress redraw across colored spans keeps only the last state of the line
        assertEquals("line1\n100%\n", Ansi.strip("line1\n\u001B[32m10%\u001B[0m\r\u001B[32m100%\u001B[0m\n"))
        // a \r right before \n (CRLF split by a color code) does not eat the line
        assertEquals("ok\n", Ansi.strip("ok\r\u001B[0m\n"))
        // inverse swaps colors
        val inv = Ansi.parse("\u001B[31;7mX").single()
        assertEquals(1, inv.bg); assertEquals(0, inv.fg)
    }

    // ---------------------------------------------------------------- command display

    @Test fun commandDisplayRemovesCmdPrefixAndEscapes() {
        assertEquals("npm run build", CommandDisplay.clean("cmd=npm run build"))
        assertEquals("echo \"hi\" > a.txt", CommandDisplay.clean("cmd=\"echo \\\"hi\\\" > a.txt\""))
        assertEquals("grep -r \"DD\\.\" src", CommandDisplay.clean("grep -r \\\"DD\\\\.\\\" src"))
        assertEquals("python -m pytest -q", CommandDisplay.fromToolArgs("run_command", """{"cmd":"python -m pytest -q","cwd":"."}"""))
        assertEquals("sed -n '1,5p' \"a b.txt\"", CommandDisplay.fromToolArgs("run_command", """{"cmd":"sed -n '1,5p' \"a b.txt\""}"""))
        assertEquals("pkg install python nodejs-lts", CommandDisplay.fromToolArgs("install_package", """{"names":["python","nodejs-lts"]}"""))
        // broken JSON still yields the command
        assertEquals("ls -la", CommandDisplay.fromToolArgs("run_command", """{"cmd": "ls -la", "cwd": """))
        assertEquals("pattern: DD\\.  path: src", CommandDisplay.argsSummary("""{"pattern":"DD\\.","path":"src"}"""))
    }

    @Test fun terminalResultParsesRenderOutput() {
        val r = CmdResult("hello\nworld", "warn", 2, null, 1530).render()
        val t = TerminalResult.parse(r)
        assertEquals(2, t.exitCode); assertEquals(1530L, t.durationMs); assertFalse(t.ok)
        assertEquals("hello\nworld", t.stdout); assertEquals("warn", t.stderr)
        assertFalse(t.output.contains("exit code")); assertFalse(t.output.contains("---"))
        val e = TerminalResult.parse(CmdResult("", "", null, "Timed out after 5s").render())
        assertEquals("Timed out after 5s", e.error); assertFalse(e.ok)
        assertTrue(TerminalResult.parse("User declined to run the command.", isError = true).declined)
        assertEquals("1.5 s", TerminalResult.formatDuration(1530)); assertEquals("850 ms", TerminalResult.formatDuration(850))
        assertEquals("2m 05s", TerminalResult.formatDuration(125_000))
    }

    // ---------------------------------------------------------------- grouping & Apply

    @Test fun stepGroupingCollapsesConsecutiveSteps() {
        data class M(val id: Int, val tool: Boolean)
        val list = listOf(M(1, false), M(2, true), M(3, true), M(4, true), M(5, false), M(6, true), M(7, false))
        val g = StepGrouping.group(list, minRun = 2, key = { it.id }) { it.tool }
        assertEquals(5, g.size)
        val grp = g[1] as StepGrouping.Item.Group
        assertEquals(listOf(2, 3, 4), grp.items.map { it.id })
        assertTrue(g[3] is StepGrouping.Item.Single)   // a lone step is not grouped
        assertEquals(3, StepGrouping.group(listOf(M(1, true), M(2, true), M(3, true)), minRun = 4, key = { it.id }) { it.tool }.size)
    }

    @Test fun applyOnlyForCodeWithTargetFile() {
        assertTrue(ApplyRules.eligible("kotlin", "app/src/Main.kt"))
        assertTrue(ApplyRules.eligible("", "index.html"))
        assertTrue(ApplyRules.eligible(null, "Dockerfile"))
        assertFalse(ApplyRules.eligible("kotlin", null))
        assertFalse(ApplyRules.eligible("bash", "run.sh"))
        assertFalse(ApplyRules.eligible("text", "notes.txt"))
        assertFalse(ApplyRules.eligible("output", "log.txt"))
        assertFalse(ApplyRules.eligible("js", "src/folder"))
    }

    // ---------------------------------------------------------------- installer

    @Test fun installProgressParsing() {
        assertEquals(10, InstallOutput.percent("dlstatus:1:20.0000:Retrieving file 1 of 5"))
        assertEquals(75, InstallOutput.percent("pmstatus:git:50.0000:Installing git"))
        assertEquals(50, InstallOutput.percent("(2/4) Installing python3 (3.12)"))
        assertEquals(85, InstallOutput.percent("Setting up git (2.45.0) ..."))
        assertNull(InstallOutput.percent("random line"))
        assertTrue(InstallOutput.isNoise("pmstatus:git:50:Installing"))
        assertEquals(setOf("git", "python"), PackageDetect.parse("PA_INSTALLED git\nnoise\n\u001B[0mPA_INSTALLED python\n"))
        assertTrue(PackageDetect.termuxScript(listOf("git")).contains("dpkg -s git"))
        assertTrue(PackageDetect.alpineScript(listOf("python")).contains("apk info -e python3 py3-pip"))
    }

    @Test fun installSessionStateAndPersistence() {
        var s = InstallSession().withPackages(listOf("git", "python", "clang"))
        s = s.detected(setOf("git"), 100)
        assertTrue(s.pkg("git")!!.ticked); assertEquals(PkgState.INSTALLED, s.pkg("git")!!.status)
        s = s.queue(listOf("git", "python", "clang"))
        assertEquals(PkgState.INSTALLED, s.pkg("git")!!.status)   // already installed stays ticked
        assertEquals(PkgState.QUEUED, s.pkg("python")!!.status)
        s = s.started("python").progress("python", 40).progress("python", 20)
        assertEquals(40, s.pkg("python")!!.percent)                // never goes back
        s = s.progress("python", 150); assertEquals(99, s.pkg("python")!!.percent)
        s = s.finished("python", true).appendLog("Setting up python\n")
        assertEquals(100, s.pkg("python")!!.percent); assertTrue(s.pkg("python")!!.ticked)
        s = s.started("clang").progress("clang", 30)
        // survives a process restart: interrupted packages become failed, ticks and log stay
        val back = InstallSession.decode(s.encode())!!.afterRestart()
        assertFalse(back.running)
        assertEquals(PkgState.FAILED, back.pkg("clang")!!.status); assertEquals(InstallSession.INTERRUPTED, back.pkg("clang")!!.error)
        assertTrue(back.pkg("python")!!.ticked && back.pkg("git")!!.ticked)
        assertTrue(back.log.contains("Setting up python"))
        // a removed package loses its tick on the next detect
        assertFalse(back.detected(setOf("python"), 200).pkg("git")!!.ticked)
        assertNull(InstallSession.decode("{broken"))
    }

    @Test fun logTailKeepsWholeLines() {
        val log = "first line\nsecond line\nthird line\n"
        assertEquals("third line\n", LogText.tailLines(log, 15))
        assertEquals("second line\nthird line\n", LogText.tailLines(log, 25))
        assertEquals(log, LogText.tailLines(log, 1000))
        val sp = LogText.LineSplitter()
        assertEquals(listOf("ab"), sp.feed("ab\r\ncd"))
        assertEquals(listOf("cdef"), sp.feed("ef\n"))
        assertNull(sp.flush())
    }

    // ---------------------------------------------------------------- Termux issues & Xiaomi

    @Test fun termuxErrorTwoDetection() {
        assertEquals(TermuxIssue.ALLOW_EXTERNAL_APPS, TermuxIssues.detect("Termux error 2: RunCommandService requires `allow-external-apps` property to be set to `true` in `~/.termux/termux.properties` file."))
        assertEquals(TermuxIssue.ALLOW_EXTERNAL_APPS, TermuxIssues.detect("Termux error 2: failed"))
        assertEquals(TermuxIssue.PERMISSION, TermuxIssues.detect("Permission com.termux.permission.RUN_COMMAND not granted (Settings → Execution)."))
        assertEquals(TermuxIssue.NOT_INSTALLED, TermuxIssues.detect("Termux is not installed (Settings → Execution)."))
        assertEquals(TermuxIssue.NOT_STARTED, TermuxIssues.detect("Termux did not start the command. Check that allow-external-apps=true, that termux-setup-storage was granted in Termux, and that Termux is not battery-restricted."))
        assertEquals(TermuxIssue.STORAGE, TermuxIssues.detect(null, "bash: cd: /storage/emulated/0/PocketAgent: Permission denied"))
        assertNull(TermuxIssues.detect("exit 1", "make: *** [all] Error 1"))
        assertTrue(TermuxIssues.FIX_CMD.startsWith("mkdir -p ~/.termux && echo \"allow-external-apps=true\" >> ~/.termux/termux.properties"))
        assertTrue(TermuxIssues.FIX_CMD.endsWith("termux-reload-settings"))
    }

    @Test fun xiaomiDetection() {
        assertTrue(DeviceQuirks.isXiaomi("Xiaomi", "Redmi"))
        assertTrue(DeviceQuirks.isXiaomi("unknown", "POCO"))
        assertTrue(DeviceQuirks.isXiaomi("xiaomi ", null))
        assertFalse(DeviceQuirks.isXiaomi("samsung", "samsung"))
        assertFalse(DeviceQuirks.isXiaomi(null, null))
        assertEquals("HyperOS 1.0", DeviceQuirks.romLabel("OS1.0", "V816"))
        assertEquals("MIUI 14", DeviceQuirks.romLabel("", "V14"))
        assertNull(DeviceQuirks.romLabel(null, null))
        assertEquals("com.miui.securitycenter", DeviceQuirks.AUTOSTART_COMPONENTS.first().first)
    }

    // ---------------------------------------------------------------- resume

    @Test fun taskResumeStateSerialization() {
        val now = 1_000_000_000L
        val tasks = listOf(ActiveTask(3, 7, now - 5000, now - 1000, 0, "run_command"), ActiveTask(1, 2, now - 9000, now - 2000, 3))
        val back = TaskResume.decode(TaskResume.encode(tasks))
        assertEquals(listOf(1L, 3L), back.map { it.chatId })
        assertEquals(7, back.first { it.chatId == 3L }.step)
        assertEquals(emptyList<ActiveTask>(), TaskResume.decode("not json"))
        // resume: not running, not stale, under the resume limit
        val go = TaskResume.toResume(back + ActiveTask(9, 1, 0, now - TaskResume.STALE_MS - 1), runningNow = setOf(5L), now = now)
        assertEquals(listOf(3L), go.map { it.chatId })   // 1 hit MAX_RESUMES, 9 is stale
        assertTrue(TaskResume.toResume(back, setOf(3L), now).isEmpty())
        val calls = listOf(ToolCall("a", "read_file", "{}"), ToolCall("b", "run_command", "{}"))
        assertEquals(listOf("b"), TaskResume.missingCalls(calls, setOf("a")).map { it.id })
        assertEquals(8, TaskResume.nextStep(7, 50)); assertEquals(50, TaskResume.nextStep(60, 50))
        // file store round trip
        val f = File.createTempFile("tasks", ".json"); f.delete()
        val st = ActiveTaskStore(f)
        st.put(ActiveTask(4, 1, now, now)); st.update(4) { it.copy(step = 5) }
        assertEquals(5, ActiveTaskStore(f).get(4)!!.step)
        st.remove(4); assertTrue(ActiveTaskStore(f).all().isEmpty())
        f.delete()
    }

    // ---------------------------------------------------------------- notifications

    @Test fun notificationTexts() {
        val w = NotifText.Words("Thinking", "Running", "Editing", "Reading", "Searching", "Approve?", "Connect?", "Subs", "Compacting")
        assertEquals("$ npm test", NotifText.step("run_command", """{"cmd":"npm test"}""", w))
        assertEquals("$ make", NotifText.step("run_command", null, w, command = "make\nmore"))
        assertEquals("Editing src/App.kt", NotifText.step("edit_file", """{"path":"src/App.kt","old_string":"a"}""", w))
        assertEquals("Thinking", NotifText.step(null, null, w))
        assertEquals("Approve?", NotifText.step("awaiting_approval", null, w))
        assertEquals("Fixed the bug in App.kt • added a test", NotifText.summary("## Fixed\n**Fixed** the bug in `App.kt`\n- added a test\n```kotlin\nx\n```").let { it.removePrefix("Fixed ") })
        val long = NotifText.summary("word ".repeat(100), 50)
        assertTrue(long.endsWith("…") && long.length <= 51)
        assertEquals(2, NotifText.changedFiles(listOf("a.kt" to "accepted", "./a.kt" to "accepted", "b.kt" to "accepted", "c.kt" to "rejected")))
        assertEquals("Done\n2 files", NotifText.finishBody("Done", 2, { "$it files" }, "fallback"))
        assertEquals("fallback", NotifText.finishBody("", 0, { "$it files" }, "fallback"))
    }
}
