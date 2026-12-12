package com.pocketagent.app.termux

/**
 * Recognizes RUN_COMMAND failures (pure; unit-tested) so the app can show a guide card with the exact fix
 * instead of a raw error. Termux reports `allow-external-apps` problems as "Termux error 2: RunCommandService requires
 * `allow-external-apps` property …" (Errno.ERRNO_FAILED = 2).
 */
enum class TermuxIssue {
    /** allow-external-apps is not true in ~/.termux/termux.properties (error 2) */
    ALLOW_EXTERNAL_APPS,
    /** Pocket Agent lacks com.termux.permission.RUN_COMMAND */
    PERMISSION,
    NOT_INSTALLED,
    /** Termux never ran the command: usually killed/blocked by battery saver (MIUI/HyperOS) or the properties fix is missing */
    NOT_STARTED,
    /**
     * Termux cannot read/write shared storage: its storage permission ("Files and media") is not granted. v1.3.2: also
     * covers EPERM ("Operation not permitted") — Termux targets an old SDK and never gets "All files access"; the fix is
     * `termux-setup-storage` in Termux (or Permissions → Files and media → Allow).
     */
    STORAGE,
    /** Termux never answered (no result callback): not running / blocked from starting in the background */
    NOT_RUNNING,
    /** Termux was never opened, so its bootstrap (bash, pkg) is not installed yet */
    NOT_BOOTSTRAPPED,
}

object TermuxIssues {
    /** The one-line fix the guide card shows (copy → paste in Termux). */
    const val FIX_CMD = "mkdir -p ~/.termux && echo \"allow-external-apps=true\" >> ~/.termux/termux.properties && termux-reload-settings"
    const val STORAGE_CMD = "termux-setup-storage"

    private val errNo = Regex("Termux error (\\d+)")

    /** Markers the runner puts at the start of its own error messages (v1.2 device fix: one exact cause per failure). */
    const val M_PERMISSION = "[termux:permission]"
    const val M_NO_RESPONSE = "[termux:no-response]"
    const val M_NO_OUTPUT = "[termux:no-output]"
    const val M_BLOCKED = "[termux:blocked]"

    private val sharedPath = Regex("/storage/emulated/|/sdcard/|storage/shared|/storage/self/primary")
    /** bash printed a message of its own ("…/usr/bin/bash: line 4: …"): bash exists, so the bootstrap is installed. */
    private val bashRan = Regex("(usr/bin/(bash|sh)|^bash): line \\d+:", RegexOption.MULTILINE)

    /** True when the text shows that Termux's bash ran (so Termux is installed, opened and executing commands). */
    fun bashRan(text: String): Boolean = bashRan.containsMatchIn(text)

    /** Shared-storage problems only (used for commands that ran and failed): EPERM or EACCES on shared storage → storage permission. */
    fun detectStorage(text: String): TermuxIssue? = when {
        text.contains("Operation not permitted", ignoreCase = true) && sharedPath.containsMatchIn(text) -> TermuxIssue.STORAGE
        text.contains("Permission denied") && sharedPath.containsMatchIn(text) -> TermuxIssue.STORAGE
        else -> null
    }

    fun detect(error: String?, output: String? = null): TermuxIssue? {
        val e = error.orEmpty()
        val all = e + "\n" + output.orEmpty()
        return when {
            e.startsWith(M_PERMISSION) -> TermuxIssue.PERMISSION
            e.startsWith(M_NO_RESPONSE) || e.startsWith(M_BLOCKED) -> TermuxIssue.NOT_RUNNING
            e.contains("did not start the command", ignoreCase = true) -> TermuxIssue.NOT_STARTED
            all.contains("allow-external-apps", ignoreCase = true) -> TermuxIssue.ALLOW_EXTERNAL_APPS
            // v1.3.1 device fix: EPERM on shared storage is checked before the bootstrap test (the output also has "No such file")
            all.contains("Operation not permitted", ignoreCase = true) && sharedPath.containsMatchIn(all) -> TermuxIssue.STORAGE
            !bashRan(all) && (all.contains("/usr/bin/bash") || all.contains("files/usr/bin")) &&
                (all.contains("No such file", true) || all.contains("not found", true) || all.contains("does not exist", true)) -> TermuxIssue.NOT_BOOTSTRAPPED
            e.startsWith(M_NO_OUTPUT) -> TermuxIssue.STORAGE
            e.contains("did not start the command", ignoreCase = true) -> TermuxIssue.NOT_STARTED
            all.contains("allow-external-apps", ignoreCase = true) -> TermuxIssue.ALLOW_EXTERNAL_APPS
            e.contains("Termux is not installed", ignoreCase = true) -> TermuxIssue.NOT_INSTALLED
            e.contains("RUN_COMMAND not granted", ignoreCase = true) || (e.contains("Permission Denial", ignoreCase = true) && e.contains("RUN_COMMAND")) ||
                (e.contains("requires", ignoreCase = true) && e.contains("com.termux.permission.RUN_COMMAND")) -> TermuxIssue.PERMISSION
            e.contains("ForegroundServiceStartNotAllowed", ignoreCase = true) || e.contains("not allowed to start service", ignoreCase = true) ||
                e.contains("app is in background", ignoreCase = true) -> TermuxIssue.NOT_RUNNING
            errNo.find(e)?.groupValues?.get(1) == "2" -> TermuxIssue.ALLOW_EXTERNAL_APPS
            e.contains("Termux refused the request", ignoreCase = true) -> TermuxIssue.PERMISSION
            (e + output.orEmpty()).let { (it.contains("/storage/emulated/0") || it.contains("storage/shared")) && it.contains("Permission denied") } -> TermuxIssue.STORAGE
            else -> null
        }
    }

    /** The text after a runner marker (shown verbatim under "Details"). */
    fun details(error: String?): String? = error?.let { e -> listOf(M_PERMISSION, M_NO_RESPONSE, M_NO_OUTPUT, M_BLOCKED).firstOrNull { e.startsWith(it) }?.let { e.removePrefix(it).trim() } ?: e }
}

/** v1.2 "Termux check": each condition RUN_COMMAND needs, reported separately (pure; unit-tested). null = cannot be read. */
object TermuxDoctor {
    /** Issues that can only happen after Termux's bash ran a command (so allow-external-apps and the bootstrap are fine). */
    private val RAN = setOf(TermuxIssue.STORAGE)
    enum class Check { INSTALLED, PERMISSION, VISIBILITY, ALLOW_EXTERNAL_APPS, BOOTSTRAP, STORAGE, BACKGROUND, OVERLAY }

    fun evaluate(
        installedOk: Boolean, playStore: Boolean, permission: Boolean, connected: Boolean, issue: TermuxIssue?,
        termuxBatteryOk: Boolean?, overlayOk: Boolean?,
        termuxStorage: Boolean? = null, storageNeeded: Boolean = true,
    ): Map<Check, Boolean?> = linkedMapOf(
        Check.INSTALLED to (installedOk && !playStore),
        Check.PERMISSION to permission,
        Check.VISIBILITY to true,   // <queries><package android:name="com.termux"/> is declared in the manifest
        Check.ALLOW_EXTERNAL_APPS to when { issue == TermuxIssue.ALLOW_EXTERNAL_APPS -> false; connected || issue in RAN -> true; else -> null },
        Check.BOOTSTRAP to when { issue == TermuxIssue.NOT_BOOTSTRAPPED -> false; connected || issue in RAN -> true; else -> null },
        Check.STORAGE to when { issue == TermuxIssue.STORAGE -> false; termuxStorage != null -> termuxStorage; connected && issue == null -> true; else -> null },
        Check.BACKGROUND to when { issue == TermuxIssue.NOT_RUNNING || issue == TermuxIssue.NOT_STARTED -> false; else -> termuxBatteryOk },
        Check.OVERLAY to overlayOk,
    ).apply {
        // v1.3.2: storage matters only when projects live in shared storage (plain commands run in Termux's home)
        if (!storageNeeded && issue != TermuxIssue.STORAGE) remove(Check.STORAGE)
    }

    /** The first failing check (the one the single install-blocker card explains). */
    fun firstProblem(m: Map<Check, Boolean?>): Check? = m.entries.firstOrNull { it.value == false }?.key
}
