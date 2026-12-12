package com.pocketagent.app.termux

/**
 * v1.3.2: when (and where) a Termux problem is shown inside a chat. Pure; unit-tested (TermuxBannerTest).
 *
 * Rules (device feedback on v1.3.1, where a global setup card filled half of an empty chat):
 *  - nothing is shown proactively: a chat shows a problem only after a command that ran FROM THAT CHAT failed with it,
 *    and the compact banner is attached to the run block of the chat's latest command result;
 *  - × dismisses an issue type persistently; it stays hidden until a later Termux run succeeds and the issue happens again;
 *  - a successful Termux run (anywhere) clears every chat's banner and re-arms the dismissed types;
 *  - the Xiaomi/HyperOS battery tip belongs only to "Termux never answered" problems, never to storage (EPERM) problems,
 *    and "Already done" hides it for good.
 */
object TermuxBanner {
    /** Tools whose result is a Termux command run (the banner attaches under the latest of these in the chat). */
    val COMMAND_TOOLS = setOf("run_command", "run_diagnostics", "install_package")

    data class State(val byChat: Map<Long, TermuxIssue> = emptyMap(), val dismissed: Set<TermuxIssue> = emptySet())

    /**
     * A Termux run finished. [success] = Termux answered and ran the command with no recognized problem.
     * [chatId] is the chat the command came from (null for setup checks, probes and other non-chat runs).
     */
    fun onRun(s: State, chatId: Long?, issue: TermuxIssue?, success: Boolean): State = when {
        success -> State()
        issue != null && chatId != null -> s.copy(byChat = s.byChat + (chatId to issue))
        else -> s
    }

    /** × on the banner: hide this issue type (persisted) and drop the chat's banner. */
    fun dismiss(s: State, chatId: Long, issue: TermuxIssue): State = State(s.byChat - chatId, s.dismissed + issue)

    /** The issue the chat's banner shows, or null. [hasCommandResult] = the chat contains a command tool result. */
    fun visible(s: State, chatId: Long, general: Boolean, hasCommandResult: Boolean): TermuxIssue? =
        if (general || !hasCommandResult) null else s.byChat[chatId]?.takeIf { it !in s.dismissed }

    /** Index of the run (list of tool names per run block) the banner attaches to: the latest run with a command result; -1 = none. */
    fun anchor(runsToolNames: List<List<String?>>): Int = runsToolNames.indexOfLast { names -> names.any { it in COMMAND_TOOLS } }

    /** Battery / autostart tip: only when Termux never answered or never started the command, and not marked done. */
    fun showBatteryTip(issue: TermuxIssue?, alreadyDone: Boolean): Boolean =
        !alreadyDone && (issue == TermuxIssue.NOT_RUNNING || issue == TermuxIssue.NOT_STARTED)

    /** Persisted form of [State.dismissed] (issue names). Unknown names (older/newer versions) are dropped. */
    fun decodeDismissed(names: Set<String>?): Set<TermuxIssue> = names.orEmpty().mapNotNull { n -> TermuxIssue.entries.firstOrNull { it.name == n } }.toSet()
    fun encodeDismissed(set: Set<TermuxIssue>): Set<String> = set.map { it.name }.toSet()
}

/** v1.3.2 pure helpers for Termux storage + the legacy output channel. */
object TermuxStorage {
    /** One-shot migration: the legacy shared-folder output switch is forced off once for every existing install. */
    fun sharedIpcAfterMigration(stored: Boolean, migrated: Boolean): Boolean = if (migrated) stored else false

    /**
     * Output channel: the legacy shared-folder log is used only for a command inside a project folder (cwd given) when the
     * user opted in and Pocket Agent can write the shared folder. Plain commands (no project folder) always run in Termux's
     * $HOME with the result-PendingIntent channel, so they never need storage access.
     */
    fun useSharedChannel(optIn: Boolean, hasProjectCwd: Boolean, appCanWriteShared: Boolean): Boolean = optIn && hasProjectCwd && appCanWriteShared

    /** Whether the Termux-storage hint is needed: projects live in shared storage and Termux's storage permission isn't known granted. */
    fun needsStorageHint(projectsShared: Boolean, termuxStorageGranted: Boolean?): Boolean = projectsShared && termuxStorageGranted != true

    /** The one command that grants Termux its storage permission (shows Android's "Files and media" dialog, creates ~/storage). */
    const val SETUP_CMD = "termux-setup-storage"
}
