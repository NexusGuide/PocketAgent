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
    /** Termux cannot read shared storage: termux-setup-storage not granted */
    STORAGE,
}

object TermuxIssues {
    /** The one-line fix the guide card shows (copy → paste in Termux). */
    const val FIX_CMD = "mkdir -p ~/.termux && echo \"allow-external-apps=true\" >> ~/.termux/termux.properties && termux-reload-settings"
    const val STORAGE_CMD = "termux-setup-storage"

    private val errNo = Regex("Termux error (\\d+)")

    fun detect(error: String?, output: String? = null): TermuxIssue? {
        val e = error.orEmpty()
        val all = e + "\n" + output.orEmpty()
        return when {
            e.contains("did not start the command", ignoreCase = true) -> TermuxIssue.NOT_STARTED
            all.contains("allow-external-apps", ignoreCase = true) -> TermuxIssue.ALLOW_EXTERNAL_APPS
            e.contains("Termux is not installed", ignoreCase = true) -> TermuxIssue.NOT_INSTALLED
            e.contains("RUN_COMMAND not granted", ignoreCase = true) || (e.contains("Permission Denial", ignoreCase = true) && e.contains("RUN_COMMAND")) ||
                (e.contains("requires", ignoreCase = true) && e.contains("com.termux.permission.RUN_COMMAND")) -> TermuxIssue.PERMISSION
            e.contains("not allowed to start service", ignoreCase = true) ||
                e.contains("app is in background", ignoreCase = true) -> TermuxIssue.NOT_STARTED
            errNo.find(e)?.groupValues?.get(1) == "2" -> TermuxIssue.ALLOW_EXTERNAL_APPS
            e.contains("Termux refused the request", ignoreCase = true) -> TermuxIssue.ALLOW_EXTERNAL_APPS
            (e + output.orEmpty()).let { (it.contains("/storage/emulated/0") || it.contains("storage/shared")) && it.contains("Permission denied") } -> TermuxIssue.STORAGE
            else -> null
        }
    }
}
