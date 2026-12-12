package com.pocketagent.app.agent

import kotlinx.serialization.json.*
import java.io.File

/**
 * v1.4 batch 2: agent-written skills (`skill_create`, `skill_patch`). The agent turns a procedure that worked into a reusable
 * skill; the user approves it on a plain-language card (it asks unless the user chose Full auto or allowed it for the chat).
 * Skills are written atomically into the existing skill repo (app-wide filesDir/skills or the project's .pocketagent/skills),
 * so they show up — editable and deletable — in Settings → Skills. Pure validation, unit-tested.
 */
object SkillWrites {
    const val CREATE = "skill_create"
    const val PATCH = "skill_patch"
    val TOOLS = setOf(CREATE, PATCH)
    val NAME = Regex("^[a-z0-9][a-z0-9-]{1,47}$")
    const val MAX_DESCRIPTION = 300
    const val MAX_BODY = 20_000
    const val AUTHOR = "agent"

    data class Create(val name: String, val description: String, val body: String, val project: Boolean)
    data class Patch(val name: String, val oldString: String?, val newString: String?, val description: String?, val body: String?)
    /** The approved write: what the file will contain. */
    data class Planned(val name: String, val description: String, val body: String, val file: File?, val project: Boolean, val before: Skill?)

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    private fun obj(json: String?): JsonObject? = runCatching { com.pocketagent.app.data.AppJson.parseToJsonElement(json?.ifBlank { "{}" } ?: "{}").jsonObject }.getOrNull()

    private fun checkBody(body: String, secrets: Collection<String>): String? = when {
        body.isBlank() -> "body (the skill's markdown instructions) must not be empty."
        body.length > MAX_BODY -> "body is too long (${body.length} chars, max $MAX_BODY). Keep a skill to the essential steps."
        secrets.any { it.length >= 6 && body.contains(it) } -> "body contains a saved secret value. Never put keys or tokens in a skill; refer to {{secret:NAME}} instead."
        else -> null
    }

    private fun checkDescription(d: String): String? = when {
        d.isBlank() -> "description required: one line saying when to use the skill."
        d.length > MAX_DESCRIPTION -> "description is too long (max $MAX_DESCRIPTION chars)."
        else -> null
    }

    fun occurrences(s: String, sub: String): Int {
        var n = 0; var i = s.indexOf(sub)
        while (i >= 0) { n++; i = s.indexOf(sub, i + sub.length) }
        return n
    }

    fun normalizeDescription(d: String) = d.replace(Regex("\\s+"), " ").trim()

    /**
     * Validates a skill_create call. [existing] = the skills visible to this chat (built-in, app, project).
     * Returns the planned write, or the error to send back to the model.
     */
    fun planCreate(argsJson: String?, existing: List<Skill>, repo: SkillRepo, projectRoot: File?, secrets: Collection<String> = emptyList()): Pair<Planned?, String?> {
        val o = obj(argsJson) ?: return null to "Invalid JSON arguments."
        val name = o.s("name")?.trim().orEmpty()
        if (!NAME.matches(name)) return null to "name must be 2-48 characters of lowercase a-z, 0-9 and '-', starting with a letter or digit (e.g. \"release-android-apk\")."
        val desc = normalizeDescription(o.s("description").orEmpty())
        checkDescription(desc)?.let { return null to it }
        val body = o.s("body")?.trim().orEmpty()
        checkBody(body, secrets)?.let { return null to it }
        val project = when (o.s("scope")?.trim()?.lowercase()) { null, "", "app", "global" -> false; "project" -> true; else -> return null to "scope must be app or project." }
        if (project && projectRoot == null) return null to "scope=project needs a project; use scope=app."
        existing.firstOrNull { it.name.equals(name, true) }?.let { s ->
            return null to if (s.source == "builtin") "\"$name\" is a built-in skill and cannot be replaced; choose another name."
            else "A skill named \"$name\" already exists (${s.source}). Use skill_patch to change it, or choose another name."
        }
        val dir = if (project) repo.projectDir(projectRoot!!) else repo.appDir
        return Planned(name, desc, body, File(dir, "$name.md"), project, null) to null
    }

    /** Validates a skill_patch call: exact old_string → new_string in the body, and/or a new description / full body. */
    fun planPatch(argsJson: String?, existing: List<Skill>, secrets: Collection<String> = emptyList()): Pair<Planned?, String?> {
        val o = obj(argsJson) ?: return null to "Invalid JSON arguments."
        val name = o.s("name")?.trim().orEmpty()
        if (name.isEmpty()) return null to "name required (the skill to change)."
        val s = existing.firstOrNull { it.name.equals(name, true) } ?: return null to "No skill named \"$name\". Existing: ${existing.joinToString { it.name }}"
        if (s.source == "builtin" || s.file == null) return null to "\"${s.name}\" is a built-in skill and cannot be changed. Create a new skill (skill_create) with another name instead."
        val old = o.s("old_string"); val new = o.s("new_string"); val fullBody = o.s("body")?.trim()?.ifEmpty { null }
        val desc = o.s("description")?.let { normalizeDescription(it) }?.ifEmpty { null }
        if (old == null && fullBody == null && desc == null) return null to "Give old_string + new_string (exact text in the skill's body), or body (the full new body), and/or description."
        if (old != null && fullBody != null) return null to "Use either old_string/new_string or body, not both."
        var body = s.body
        if (old != null) {
            if (old.isEmpty()) return null to "old_string is empty."
            val n = occurrences(body, old)
            if (n == 0) return null to "old_string not found in skill \"${s.name}\". Call load_skill(\"${s.name}\") and use the exact text."
            if (n > 1) return null to "old_string matches $n times in \"${s.name}\"; include more surrounding text."
            body = body.replaceFirst(old, new ?: "")
        }
        if (fullBody != null) body = fullBody
        body = body.trim()
        checkBody(body, secrets)?.let { return null to it }
        val d = desc ?: s.description
        checkDescription(d)?.let { return null to it }
        if (body == s.body.trim() && d == s.description) return null to "The patch changes nothing."
        return Planned(s.name, d, body, s.file, s.source == "project", s) to null
    }

    /** Approval card text: "Why: <name> — <description>" big, the skill (or a before/after excerpt) behind «show details». */
    fun approvalMessage(p: Planned): String = buildString {
        append("Why: «${p.name}» — ${p.description}")
        append("\n\n")
        append(if (p.project) "Saved in this project (.pocketagent/skills/${p.file?.name})" else "Saved for all projects (app skills)")
        append("\n\n")
        if (p.before == null) append(p.body.take(4000))
        else {
            if (p.before.description != p.description) append("Description: ${p.before.description} → ${p.description}\n\n")
            val a = p.before.body.lines(); val b = p.body.lines()
            val diff = com.github.difflib.UnifiedDiffUtils.generateUnifiedDiff("before", "after", a, com.github.difflib.DiffUtils.diff(a, b), 2).drop(2).joinToString("\n")
            append(diff.ifBlank { p.body }.take(4000))
        }
    }

    /** Writes the approved skill atomically (temp file + rename). */
    fun write(repo: SkillRepo, p: Planned): File {
        val f = p.file ?: throw IllegalStateException("no file for skill ${p.name}")
        repo.write(f, p.name, p.description, p.body, AUTHOR)
        return f
    }

    fun result(p: Planned, f: File): String =
        if (p.before == null) "Saved skill \"${p.name}\" (${if (p.project) "this project" else "all projects"}). It is listed in the system prompt from the next step; the user can edit or delete it in Skills."
        else "Updated skill \"${p.name}\"."
}
