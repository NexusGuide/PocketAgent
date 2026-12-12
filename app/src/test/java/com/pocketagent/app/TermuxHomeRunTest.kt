package com.pocketagent.app

import com.pocketagent.app.exec.TermuxHomeRun
import com.pocketagent.app.exec.Utf8Chunks
import com.pocketagent.app.termux.TermuxDoctor
import com.pocketagent.app.termux.TermuxIssue
import com.pocketagent.app.termux.TermuxIssues
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** v1.3.1 device fix (HyperOS 3 / Android 16): RUN_COMMAND result channel + EPERM classification. */
class TermuxHomeRunTest {
    /** The exact text the device showed for `echo pocket-agent-ok` (shared-folder IPC, Termux without All files access). */
    private val deviceError = "[termux:no-output] Termux ran the command but its output never reached the shared folder (/storage/emulated/0/PocketAgent/.run/6449434f) In Termux run termux-setup-storage and allow file access.\n" +
        "/data/data/com.termux/files/usr/bin/bash: line 4: /storage/emulated/0/PocketAgent/.run/6449434f/log: Operation not permitted\n" +
        "/data/data/com.termux/files/usr/bin/bash: line 4: /storage/emulated/0/PocketAgent/.run/6449434f/exit.tmp: Operation not permitted\n" +
        "mv: cannot stat '/storage/emulated/0/PocketAgent/.run/6449434f/exit.tmp': No such file or directory"

    @Test fun devicePermErrorIsAllFilesAccessNotBootstrap() {
        assertEquals(TermuxIssue.STORAGE, TermuxIssues.detect(deviceError))
        assertEquals(TermuxIssue.STORAGE, TermuxIssues.detect("✗ $deviceError"))
        assertEquals(TermuxIssue.STORAGE, TermuxIssues.detect(null, deviceError))
        assertNotEquals(TermuxIssue.NOT_BOOTSTRAPPED, TermuxIssues.detect(deviceError))
        assertTrue(TermuxIssues.bashRan(deviceError))
    }

    @Test fun bashOutputNeverMeansNotBootstrapped() {
        val ran = "/data/data/com.termux/files/usr/bin/bash: line 1: foo: command not found"
        assertNotEquals(TermuxIssue.NOT_BOOTSTRAPPED, TermuxIssues.detect("exit 127", ran))
        val ran2 = "/data/data/com.termux/files/usr/bin/bash: line 3: cd: /x: No such file or directory"
        assertNotEquals(TermuxIssue.NOT_BOOTSTRAPPED, TermuxIssues.detect(ran2))
        // bash itself missing (Termux never opened) is still recognized
        assertEquals(TermuxIssue.NOT_BOOTSTRAPPED, TermuxIssues.detect("Termux error 1: Failed to execute /data/data/com.termux/files/usr/bin/bash: No such file or directory"))
    }

    @Test fun storageDetectionForCommandsThatRan() {
        assertEquals(TermuxIssue.STORAGE, TermuxIssues.detectStorage("mkdir: cannot create directory '/storage/emulated/0/PocketAgent/projects/app/build': Operation not permitted"))
        assertEquals(TermuxIssue.STORAGE, TermuxIssues.detectStorage("ls: cannot open directory '/storage/emulated/0/PocketAgent/projects': Permission denied"))
        assertNull(TermuxIssues.detectStorage("ping: socket: Operation not permitted"))
        assertNull(TermuxIssues.detectStorage("BUILD FAILED"))
    }

    @Test fun doctorMarksBootstrapOkAndStorageBadOnEperm() {
        val m = TermuxDoctor.evaluate(true, false, true, false, TermuxIssue.STORAGE, true, true)
        assertEquals(true, m[TermuxDoctor.Check.BOOTSTRAP]); assertEquals(true, m[TermuxDoctor.Check.ALLOW_EXTERNAL_APPS])
        assertEquals(false, m[TermuxDoctor.Check.STORAGE]); assertEquals(TermuxDoctor.Check.STORAGE, TermuxDoctor.firstProblem(m))
    }

    @Test fun parseFinalAndRest() {
        val tail = "hello\n".toByteArray()
        val out = "${TermuxHomeRun.SIZE_MARK} 6 0\n" + java.util.Base64.getEncoder().encodeToString(tail) + "\n"
        val f = TermuxHomeRun.parseFinal(out)!!
        assertEquals(6L, f.size); assertEquals(0, f.exitCode); assertArrayEquals(tail, f.tail)
        assertEquals("llo\n", String(TermuxHomeRun.rest(2, f).second))
        assertEquals(0, TermuxHomeRun.rest(6, f).second.size)
        // log bigger than the tail: the gap is reported
        val big = TermuxHomeRun.Final(100, 1, "xyz".toByteArray())
        assertEquals(97L to "xyz", TermuxHomeRun.rest(0, big).let { it.first to String(it.second) })
        assertNull(TermuxHomeRun.parseFinal("garbage"))
    }

    @Test fun parsePoll() {
        val p = TermuxHomeRun.parsePoll("R\n" + java.util.Base64.getEncoder().encodeToString("ab".toByteArray()) + "\n")!!
        assertTrue(p.running); assertEquals("ab", String(p.bytes))
        assertFalse(TermuxHomeRun.parsePoll("N\n\n")!!.running)
        assertNull(TermuxHomeRun.parsePoll("bash: x"))
    }

    @Test fun utf8ChunksKeepSplitCharacters() {
        val b = "سلام".toByteArray()
        val u = Utf8Chunks()
        assertEquals("سلام", u.feed(b.copyOfRange(0, 3)) + u.feed(b.copyOfRange(3, b.size)) + u.flush())
    }

    private fun bash(script: String, cwd: File): Pair<Int, String> {
        org.junit.Assume.assumeTrue("needs bash on the build machine", listOf("/bin/bash", "/usr/bin/bash").any { File(it).exists() })
        val p = ProcessBuilder("bash", "-c", script).directory(cwd).redirectErrorStream(false).start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(30, TimeUnit.SECONDS))
        return p.exitValue() to out
    }

    /** Runs the real wrapper and poll scripts with the host's bash (as Termux would) and decodes their stdout. */
    @Test fun wrapperEndToEndWithBash() {
        assumeTrue(File("/bin/bash").exists() || File("/usr/bin/bash").exists())
        val tmp = Files.createTempDirectory("pa-run").toFile()
        try {
            val runDir = File(tmp, "run/abc123").path
            val (ec, out) = bash(TermuxHomeRun.wrap("echo pocket-agent-ok; printf 'سلام\\n'; echo err >&2; exit 3", runDir, tmp.path), tmp)
            assertEquals(3, ec)
            val f = TermuxHomeRun.parseFinal(out)!!
            assertEquals(3, f.exitCode)
            val text = String(TermuxHomeRun.rest(0, f).second, Charsets.UTF_8)
            assertTrue(text, text.contains("pocket-agent-ok") && text.contains("سلام") && text.contains("err"))
            assertFalse("run dir is removed", File(runDir).exists())
            // cd failure goes into the log, exit 1
            val (ec2, out2) = bash(TermuxHomeRun.wrap("true", runDir, File(tmp, "missing").path), tmp)
            assertEquals(1, ec2)
            assertTrue(String(TermuxHomeRun.parseFinal(out2)!!.tail).contains("missing"))
            // a poll while a log exists
            File(runDir).mkdirs(); File(runDir, "log").writeText("0123456789"); File(runDir, "pid").writeText("1")
            val (_, pout) = bash(TermuxHomeRun.pollScript(runDir, 4, 3), tmp)
            val p = TermuxHomeRun.parsePoll(pout)!!
            assertTrue(p.running); assertEquals("456", String(p.bytes))
        } finally { tmp.deleteRecursively() }
    }

    @Test fun truncatedTailReportsGap() {
        assumeTrue(File("/bin/bash").exists() || File("/usr/bin/bash").exists())
        val tmp = Files.createTempDirectory("pa-run").toFile()
        try {
            val (_, out) = bash(TermuxHomeRun.wrap("seq 1 20000", File(tmp, "run/big1").path, tmp.path, tailBytes = 100), tmp)
            val f = TermuxHomeRun.parseFinal(out)!!
            assertEquals(100, f.tail.size)
            assertTrue(f.size > 100_000)
            assertTrue(String(f.tail).trimEnd().endsWith("20000"))
            assertEquals(f.size - 100, TermuxHomeRun.rest(0, f).first)
        } finally { tmp.deleteRecursively() }
    }
}
