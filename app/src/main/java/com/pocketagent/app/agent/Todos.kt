package com.pocketagent.app.agent

import com.pocketagent.app.data.AppJson
import com.pocketagent.app.util.Bidi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import java.io.File

/** v1.4: one item of the agent's to-do list (todo_write). status: pending | in_progress | done. */
@Serializable
data class TodoItem(val id: String, val text: String, val status: String = TodoItem.PENDING) {
    val isDone get() = status == DONE
    val isActive get() = status == IN_PROGRESS
    companion object {
        const val PENDING = "pending"
        const val IN_PROGRESS = "in_progress"
        const val DONE = "done"
    }
}

/** Pure helpers of the to-do tool (parsing, labels, prompt / compaction text). Unit-tested. */
object Todos {
    const val MAX_ITEMS = 30
    const val MAX_TEXT = 200
    val SER = ListSerializer(TodoItem.serializer())

    /** Model spellings → our three states (null = not a status). */
    fun normalizeStatus(s: String?): String? = when (s?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')) {
        "pending", "todo", "not_started", "open" -> TodoItem.PENDING
        "in_progress", "inprogress", "active", "doing", "running" -> TodoItem.IN_PROGRESS
        "done", "completed", "complete", "finished", "cancelled", "canceled" -> TodoItem.DONE
        else -> null
    }

    /**
     * todo_write arguments → the full new list (it REPLACES the old one), or an error for the model.
     * `{"items":[{"id":"1","text":"…","status":"pending"}]}`; `todos` and `content` are accepted as aliases.
     */
    fun parse(argsJson: String?): Pair<List<TodoItem>?, String?> {
        val o = runCatching { AppJson.parseToJsonElement(argsJson?.ifBlank { "{}" } ?: "{}").jsonObject }.getOrNull()
            ?: return null to "Invalid arguments: expected {\"items\": [{\"id\", \"text\", \"status\"}]}."
        val arr = (o["items"] ?: o["todos"]) as? JsonArray ?: return null to "items (array) is required: the FULL list of to-dos, each {id, text, status}."
        if (arr.size > MAX_ITEMS) return null to "Too many items (${arr.size}); keep the list to at most $MAX_ITEMS short steps."
        val out = ArrayList<TodoItem>()
        val ids = HashSet<String>()
        arr.forEachIndexed { i, e ->
            val it = e as? JsonObject ?: return null to "items[$i] must be an object {id, text, status}."
            val text = ((it["text"] ?: it["content"] ?: it["title"]) as? JsonPrimitive)?.contentOrNull?.trim()?.replace(Regex("\\s+"), " ")
            if (text.isNullOrEmpty()) return null to "items[$i].text is required."
            val id = (it["id"] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } ?: (i + 1).toString()
            if (!ids.add(id)) return null to "Duplicate id '$id' in items; ids must be unique."
            val raw = (it["status"] as? JsonPrimitive)?.contentOrNull
            val st = if (raw == null) TodoItem.PENDING else normalizeStatus(raw) ?: return null to "items[$i].status must be pending, in_progress or done (got '$raw')."
            out += TodoItem(id.take(40), if (text.length > MAX_TEXT) text.take(MAX_TEXT - 1) + "…" else text, st)
        }
        return out to null
    }

    fun doneCount(items: List<TodoItem>) = items.count { it.isDone }

    /** The item being worked on: the first in_progress one, else the first pending one (null when all are done). */
    fun current(items: List<TodoItem>): TodoItem? = items.firstOrNull { it.isActive } ?: items.firstOrNull { it.status == TodoItem.PENDING }

    fun allDone(items: List<TodoItem>) = items.isNotEmpty() && items.all { it.isDone }

    /** "۳ از ۷ انجام شد" / "3 of 7 done". */
    fun progressLabel(items: List<TodoItem>, fa: Boolean): String {
        val d = doneCount(items).toString(); val n = items.size.toString()
        return if (fa) "${Bidi.persianDigits(d)} از ${Bidi.persianDigits(n)} انجام شد" else "$d of $n done"
    }

    /** Checklist text (system prompt, compaction, tool result): "- [x] 1. …", "- [~] 2. … (in progress)", "- [ ] 3. …". */
    fun render(items: List<TodoItem>): String = items.joinToString("\n") { t ->
        when (t.status) {
            TodoItem.DONE -> "- [x] ${t.id}. ${t.text}"
            TodoItem.IN_PROGRESS -> "- [~] ${t.id}. ${t.text} (in progress)"
            else -> "- [ ] ${t.id}. ${t.text}"
        }
    }

    /** What todo_write returns to the model. */
    fun toolResult(items: List<TodoItem>): String {
        if (items.isEmpty()) return "To-do list cleared."
        val active = items.count { it.isActive }
        val warn = if (active > 1) "\nNote: $active items are in_progress; keep exactly one in progress at a time." else ""
        val next = if (allDone(items)) "\nAll items are done." else ""
        return "To-do list saved (${doneCount(items)}/${items.size} done):\n" + render(items) + warn + next
    }

    /** Section of the system prompt (and of the compaction input): the list survives compaction and restarts. */
    fun systemSection(items: List<TodoItem>): String = if (items.isEmpty()) "" else
        "# Current to-do list (yours, from todo_write — keep it up to date; send the FULL list each time)\n" + render(items)

    /** Input of the compaction call: the old summary, the transcript, and the to-do list (so the summary carries it). */
    fun compactionInput(previousSummary: String?, transcript: String, items: List<TodoItem>): String = buildString {
        previousSummary?.let { append("Previous summary:\n").append(it).append("\n\n") }
        if (items.isNotEmpty()) append("Current to-do list (keep it, with each item's state, in the summary):\n").append(render(items)).append("\n\n")
        append("Conversation to summarize:\n").append(transcript)
    }
}

/**
 * v1.4: the to-do list of each chat, kept in `filesDir/todos/<chatId>.json` (survives compaction, restarts and the
 * process dying) and mirrored in [lists] for the UI.
 */
class TodoStore(private val dir: File) {
    private val _lists = MutableStateFlow<Map<Long, List<TodoItem>>>(emptyMap())
    val lists: StateFlow<Map<Long, List<TodoItem>>> = _lists

    private fun file(chatId: Long) = File(dir, "$chatId.json")

    fun get(chatId: Long): List<TodoItem> {
        _lists.value[chatId]?.let { return it }
        val l = runCatching { AppJson.decodeFromString(Todos.SER, file(chatId).readText()) }.getOrNull() ?: emptyList()
        _lists.update { it + (chatId to l) }
        return l
    }

    fun put(chatId: Long, items: List<TodoItem>) {
        if (items.isEmpty()) file(chatId).delete()
        else com.pocketagent.app.util.AtomicFiles.writeText(file(chatId), AppJson.encodeToString(Todos.SER, items))
        _lists.update { it + (chatId to items) }
    }

    fun delete(chatId: Long) { file(chatId).delete(); _lists.update { it - chatId } }
}
