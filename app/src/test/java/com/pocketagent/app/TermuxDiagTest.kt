package com.pocketagent.app

import com.pocketagent.app.exec.InstallOutput
import com.pocketagent.app.exec.InstallSession
import com.pocketagent.app.exec.PkgState
import com.pocketagent.app.termux.TermuxDoctor
import com.pocketagent.app.termux.TermuxIssue
import com.pocketagent.app.termux.TermuxIssues
import org.junit.Assert.*
import org.junit.Test

class TermuxDiagTest {
    @Test fun eachFailureModeHasItsOwnIssue() {
        assertEquals(TermuxIssue.PERMISSION, TermuxIssues.detect(TermuxIssues.M_PERMISSION + " Android refused: Permission Denial: starting Intent requires com.termux.permission.RUN_COMMAND"))
        assertEquals(TermuxIssue.NOT_RUNNING, TermuxIssues.detect(TermuxIssues.M_NO_RESPONSE + " Termux did not answer within 10 s"))
        assertEquals(TermuxIssue.NOT_RUNNING, TermuxIssues.detect(TermuxIssues.M_BLOCKED + " ForegroundServiceStartNotAllowedException: x"))
        assertEquals(TermuxIssue.STORAGE, TermuxIssues.detect(TermuxIssues.M_NO_OUTPUT + " Termux ran the command but its output never reached the shared folder"))
        assertEquals(TermuxIssue.ALLOW_EXTERNAL_APPS, TermuxIssues.detect("Termux error 2: RunCommandService requires `allow-external-apps` property to be set to `true`"))
        assertEquals(TermuxIssue.NOT_BOOTSTRAPPED, TermuxIssues.detect("Termux error 2: The executable file at \"/data/data/com.termux/files/usr/bin/bash\" does not exist"))
        assertEquals(TermuxIssue.NOT_RUNNING, TermuxIssues.detect("IllegalStateException: Not allowed to start service Intent: app is in background"))
        assertEquals("Termux did not answer within 10 s", TermuxIssues.details(TermuxIssues.M_NO_RESPONSE + " Termux did not answer within 10 s"))
        assertEquals("Termux error 2: x", TermuxIssues.details("Termux error 2: x"))
    }

    @Test fun doctorReportsEachCondition() {
        val m = TermuxDoctor.evaluate(installedOk = true, playStore = false, permission = false, connected = false, issue = TermuxIssue.PERMISSION, termuxBatteryOk = false, overlayOk = null)
        assertEquals(false, m[TermuxDoctor.Check.PERMISSION]); assertEquals(true, m[TermuxDoctor.Check.INSTALLED]); assertNull(m[TermuxDoctor.Check.OVERLAY])
        assertEquals(TermuxDoctor.Check.PERMISSION, TermuxDoctor.firstProblem(m))
        val ok = TermuxDoctor.evaluate(true, false, true, true, null, true, true)
        assertNull(TermuxDoctor.firstProblem(ok))
        val play = TermuxDoctor.evaluate(true, true, true, false, null, null, null)
        assertEquals(TermuxDoctor.Check.INSTALLED, TermuxDoctor.firstProblem(play))
        val bg = TermuxDoctor.evaluate(true, false, true, false, TermuxIssue.NOT_RUNNING, true, true)
        assertEquals(TermuxDoctor.Check.BACKGROUND, TermuxDoctor.firstProblem(bg))
    }

    @Test fun batchInstallParsing() {
        assertEquals("git" to 75, InstallOutput.pmPackage("pmstatus:git:50:Installing git (arm64)"))
        assertEquals("nodejs-lts", InstallOutput.setUp("Setting up nodejs-lts (22.11.0) ..."))
        assertNull(InstallOutput.setUp("Unpacking git (2.47.1) ..."))
        val s = InstallSession().withPackages(listOf("git", "python")).queue(listOf("git", "python")).started("git")
        val back = s.unqueue()
        assertTrue(back.packages.all { it.status == PkgState.PENDING }); assertFalse(back.running)
    }
}
