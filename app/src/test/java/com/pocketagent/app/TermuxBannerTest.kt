package com.pocketagent.app

import com.pocketagent.app.termux.TermuxBanner
import com.pocketagent.app.termux.TermuxDoctor
import com.pocketagent.app.termux.TermuxIssue
import com.pocketagent.app.termux.TermuxIssues
import com.pocketagent.app.termux.TermuxStorage
import org.junit.Assert.*
import org.junit.Test

/** v1.3.2: when the Termux banner / storage card / battery tip is shown (device feedback on v1.3.1). */
class TermuxBannerTest {
    private val chat = 7L
    private val other = 8L

    @Test fun emptyChatShowsNothing() {
        // a global problem seen elsewhere (setup check / probe, chatId = null) never reaches a chat
        val s = TermuxBanner.onRun(TermuxBanner.State(), null, TermuxIssue.STORAGE, success = false)
        assertNull(TermuxBanner.visible(s, chat, general = false, hasCommandResult = false))
        assertNull(TermuxBanner.visible(s, chat, general = false, hasCommandResult = true))
        // even a chat-scoped issue needs a command result in the chat to attach to
        val s2 = TermuxBanner.onRun(s, chat, TermuxIssue.STORAGE, success = false)
        assertNull(TermuxBanner.visible(s2, chat, general = false, hasCommandResult = false))
    }

    @Test fun shownOnlyInTheChatWhoseCommandFailed() {
        val s = TermuxBanner.onRun(TermuxBanner.State(), chat, TermuxIssue.STORAGE, success = false)
        assertEquals(TermuxIssue.STORAGE, TermuxBanner.visible(s, chat, general = false, hasCommandResult = true))
        assertNull(TermuxBanner.visible(s, other, general = false, hasCommandResult = true))
        assertNull(TermuxBanner.visible(s, chat, general = true, hasCommandResult = true))
    }

    @Test fun dismissIsPersistentUntilASuccessfulRun() {
        var s = TermuxBanner.onRun(TermuxBanner.State(), chat, TermuxIssue.STORAGE, success = false)
        s = TermuxBanner.dismiss(s, chat, TermuxIssue.STORAGE)
        assertNull(TermuxBanner.visible(s, chat, false, true))
        // same issue again (no success in between) → still hidden, also in other chats
        s = TermuxBanner.onRun(s, chat, TermuxIssue.STORAGE, success = false)
        s = TermuxBanner.onRun(s, other, TermuxIssue.STORAGE, success = false)
        assertNull(TermuxBanner.visible(s, chat, false, true)); assertNull(TermuxBanner.visible(s, other, false, true))
        // a different issue type is not covered by the dismissal
        s = TermuxBanner.onRun(s, other, TermuxIssue.NOT_RUNNING, success = false)
        assertEquals(TermuxIssue.NOT_RUNNING, TermuxBanner.visible(s, other, false, true))
        // dismissal survives a restart (persisted names)
        val restored = TermuxBanner.State(dismissed = TermuxBanner.decodeDismissed(TermuxBanner.encodeDismissed(s.dismissed) + "OLD_GONE_VALUE"))
        assertEquals(setOf(TermuxIssue.STORAGE), restored.dismissed)
        // success re-arms: the issue occurring again after it is shown
        s = TermuxBanner.onRun(s, chat, null, success = true)
        assertTrue(s.dismissed.isEmpty())
        s = TermuxBanner.onRun(s, chat, TermuxIssue.STORAGE, success = false)
        assertEquals(TermuxIssue.STORAGE, TermuxBanner.visible(s, chat, false, true))
    }

    @Test fun laterSuccessfulRunAutoClears() {
        var s = TermuxBanner.onRun(TermuxBanner.State(), chat, TermuxIssue.STORAGE, success = false)
        s = TermuxBanner.onRun(s, other, TermuxIssue.NOT_RUNNING, success = false)
        s = TermuxBanner.onRun(s, chat, null, success = true)   // user granted the permission and re-ran
        assertNull(TermuxBanner.visible(s, chat, false, true)); assertNull(TermuxBanner.visible(s, other, false, true))
        // a failure with no recognized issue leaves things as they are
        val s2 = TermuxBanner.onRun(TermuxBanner.State(byChat = mapOf(chat to TermuxIssue.STORAGE)), chat, null, success = false)
        assertEquals(TermuxIssue.STORAGE, TermuxBanner.visible(s2, chat, false, true))
    }

    @Test fun bannerAnchorsToLatestCommandRun() {
        assertEquals(-1, TermuxBanner.anchor(emptyList()))
        assertEquals(-1, TermuxBanner.anchor(listOf(emptyList(), listOf(null, "read_file"))))
        assertEquals(3, TermuxBanner.anchor(listOf(emptyList(), listOf("run_command"), emptyList(), listOf(null, "install_package", "write_file"), listOf("read_file"))))
    }

    @Test fun batteryTipOnlyForNoAnswerAndNeverForStorage() {
        assertTrue(TermuxBanner.showBatteryTip(TermuxIssue.NOT_RUNNING, alreadyDone = false))
        assertTrue(TermuxBanner.showBatteryTip(TermuxIssue.NOT_STARTED, alreadyDone = false))
        assertFalse(TermuxBanner.showBatteryTip(TermuxIssue.NOT_RUNNING, alreadyDone = true))
        assertFalse(TermuxBanner.showBatteryTip(TermuxIssue.STORAGE, alreadyDone = false))
        assertFalse(TermuxBanner.showBatteryTip(TermuxIssue.ALLOW_EXTERNAL_APPS, alreadyDone = false))
        assertFalse(TermuxBanner.showBatteryTip(null, alreadyDone = false))
    }

    @Test fun eppermIsStorageNotAllFilesAccess() {
        val e = "bash: line 1: /storage/emulated/0/PocketAgent/.run/ab12/pid: Operation not permitted"
        assertEquals(TermuxIssue.STORAGE, TermuxIssues.detect(null, e))
        assertEquals(TermuxIssue.STORAGE, TermuxIssues.detectStorage(e))
        assertEquals("termux-setup-storage", TermuxStorage.SETUP_CMD)
        assertEquals(TermuxIssues.STORAGE_CMD, TermuxStorage.SETUP_CMD)
    }

    @Test fun sharedIpcMigratedOffOnce() {
        assertFalse(TermuxStorage.sharedIpcAfterMigration(stored = true, migrated = false))   // v1.3.1 install with it on → off
        assertFalse(TermuxStorage.sharedIpcAfterMigration(stored = false, migrated = false))
        assertTrue(TermuxStorage.sharedIpcAfterMigration(stored = true, migrated = true))     // switched on again after migration → kept
        assertFalse(TermuxStorage.sharedIpcAfterMigration(stored = false, migrated = true))
    }

    @Test fun plainCommandsNeverUseSharedStorage() {
        assertFalse(TermuxStorage.useSharedChannel(optIn = true, hasProjectCwd = false, appCanWriteShared = true))
        assertFalse(TermuxStorage.useSharedChannel(optIn = false, hasProjectCwd = true, appCanWriteShared = true))
        assertFalse(TermuxStorage.useSharedChannel(optIn = true, hasProjectCwd = true, appCanWriteShared = false))
        assertTrue(TermuxStorage.useSharedChannel(optIn = true, hasProjectCwd = true, appCanWriteShared = true))
    }

    @Test fun storageHintOnlyWhenProjectsShared() {
        assertFalse(TermuxStorage.needsStorageHint(projectsShared = false, termuxStorageGranted = false))
        assertTrue(TermuxStorage.needsStorageHint(projectsShared = true, termuxStorageGranted = false))
        assertTrue(TermuxStorage.needsStorageHint(projectsShared = true, termuxStorageGranted = null))
        assertFalse(TermuxStorage.needsStorageHint(projectsShared = true, termuxStorageGranted = true))
    }

    @Test fun doctorStorageRow() {
        // projects not in shared storage → no storage row at all (plain commands need none)
        val noShared = TermuxDoctor.evaluate(true, false, true, true, null, true, true, termuxStorage = false, storageNeeded = false)
        assertFalse(noShared.containsKey(TermuxDoctor.Check.STORAGE)); assertNull(TermuxDoctor.firstProblem(noShared))
        // shared projects and Android reports the permission missing → ✗
        val missing = TermuxDoctor.evaluate(true, false, true, true, null, true, true, termuxStorage = false, storageNeeded = true)
        assertEquals(TermuxDoctor.Check.STORAGE, TermuxDoctor.firstProblem(missing))
        val granted = TermuxDoctor.evaluate(true, false, true, true, null, true, true, termuxStorage = true, storageNeeded = true)
        assertEquals(true, granted[TermuxDoctor.Check.STORAGE])
        // a storage failure always shows, even when not "needed"
        val failed = TermuxDoctor.evaluate(true, false, true, false, TermuxIssue.STORAGE, null, null, termuxStorage = null, storageNeeded = false)
        assertEquals(false, failed[TermuxDoctor.Check.STORAGE])
        // unknown battery state is "?" (null), never ✗, unless Termux actually didn't answer
        val unknownBattery = TermuxDoctor.evaluate(true, false, true, true, null, null, true)
        assertNull(unknownBattery[TermuxDoctor.Check.BACKGROUND])
    }
}
