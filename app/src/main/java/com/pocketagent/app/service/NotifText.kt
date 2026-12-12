package com.pocketagent.app.service

import com.pocketagent.app.util.CommandDisplay

/** Text for the agent's notifications (pure; unit-tested). Localized words are passed in by the caller. */
object NotifText {
    /** Labels the caller provides from resources. */
    data class Words(
        val thinking: String, val running: String, val editing: String, val reading: String, val searching: String,
        val awaitingApproval: String, val awaitingConnection: String, val subagents: String, val compacting: String,
        val waitingNetwork: String = "Waiting for connection…", val retrying: String = "Reconnecting…",
    )

    /**
     * Human-readable current step: "$ npm test", "Editing src/App.kt", "Reading README.md"…
     * [status] is AgentManager's status ("thinking", a tool name, "awaiting_approval"…), [args] the running tool's arguments.
     */
    fun step(status: String?, args: String?, w: Words, command: String? = null): String = when (if (status?.startsWith("retrying") == true) "retrying" else status) {
        null, "", "context", "checkpoint", "thinking" -> w.thinking
        "awaiting_approval" -> w.awaitingApproval
        "awaiting_connection" -> w.awaitingConnection
        "subagents" -> w.subagents
        "compacting" -> w.compacting
        "waiting_network" -> w.waitingNetwork
        "retrying" -> w.retrying
        "run_command", "run_diagnostics", "install_package" ->
            (command ?: CommandDisplay.fromToolArgs(status, args))?.let { "$ " + it.lineSequence().first().take(80) } ?: w.running
        "write_file", "edit_file", "delete_file" -> w.editing + (path(args)?.let { " $it" } ?: "")
        "read_file", "list_dir" -> w.reading + (path(args)?.let { " $it" } ?: "")
        "search_code", "codebase_search" -> w.searching
        else -> status!!.replace('_', ' ')
    }

    private fun path(args: String?): String? = args?.let { Regex("\"path\"\\s*:\\s*\"([^\"]+)\"").find(it)?.groupValues?.get(1) }

    /** Plain one-paragraph summary from the agent's Markdown answer, cut at a word boundary. */
    fun summary(markdown: String, max: Int = 180): String {
        var inCode = false
        val plain = markdown.lineSequence()
            .filter { l -> if (l.trim().startsWith("```")) { inCode = !inCode; false } else !inCode }
            .map { it.trim().replace(Regex("^#{1,6}\\s+"), "").replace(Regex("^[-*+]\\s+"), "• ").replace(Regex("^>\\s?"), "") }
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .replace(Regex("\\*\\*|__|`"), "")
            .replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1")
            .replace(Regex("\\s+"), " ").trim()
        if (plain.length <= max) return plain
        val cut = plain.substring(0, max)
        val sp = cut.lastIndexOf(' ')
        return (if (sp > max / 2) cut.substring(0, sp) else cut).trimEnd(',', '.', '،', ':', ';') + "…"
    }

    /** Number of distinct files changed (accepted file changes) in this run. */
    fun changedFiles(changes: List<Pair<String, String?>>): Int = changes.filter { it.second == "accepted" }.map { it.first.trim().removePrefix("./") }.toSet().size

    /** Finish notification body: "<summary>" + "\n" + "<n files changed>" (the count line only when n > 0). */
    fun finishBody(summary: String, changed: Int, filesLine: (Int) -> String, fallback: String): String =
        listOfNotNull(summary.ifBlank { null } ?: fallback, if (changed > 0) filesLine(changed) else null).joinToString("\n")
}
