package com.pocketagent.app.agent

import com.pocketagent.app.data.AppJson
import com.pocketagent.app.llm.ToolCall
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * A running agent task, saved on every step so it can continue after the app is closed, swiped away or killed.
 * The conversation itself is already in Room; this records which chats were mid-run and at which step.
 */
@Serializable
data class ActiveTask(
    val chatId: Long,
    val step: Int = 0,
    val startedAt: Long = 0,
    val updatedAt: Long = 0,
    /** how many times this task was already resumed (a crash loop stops after [TaskResume.MAX_RESUMES]) */
    val resumes: Int = 0,
    val status: String = "",
)

object TaskResume {
    const val MAX_RESUMES = 3
    /** A task not updated for this long is considered abandoned (e.g. the phone was off for a day). */
    const val STALE_MS = 6 * 60 * 60 * 1000L
    private val ser = ListSerializer(ActiveTask.serializer())

    fun encode(tasks: Collection<ActiveTask>): String = AppJson.encodeToString(ser, tasks.sortedBy { it.chatId })
    fun decode(s: String?): List<ActiveTask> = s?.let { runCatching { AppJson.decodeFromString(ser, it) }.getOrNull() } ?: emptyList()

    /** Tasks to resume at app start: not running now, not stale, under the resume limit. */
    fun toResume(saved: List<ActiveTask>, runningNow: Set<Long>, now: Long): List<ActiveTask> =
        saved.filter { it.chatId !in runningNow && now - it.updatedAt < STALE_MS && it.resumes < MAX_RESUMES }

    /** Tool calls of the last assistant turn that never got a result (the process died while they ran). */
    fun missingCalls(lastCalls: List<ToolCall>, answeredIds: Set<String?>): List<ToolCall> = lastCalls.filter { it.id !in answeredIds }

    /** Step to continue from: the saved step, never past [maxSteps] - 1 (so at least one step remains). */
    fun nextStep(saved: Int, maxSteps: Int) = (saved + 1).coerceIn(1, maxOf(1, maxSteps))
}

/** File-backed set of [ActiveTask]s (small JSON file, written on every change). */
class ActiveTaskStore(private val file: File) {
    private val lock = Any()
    private var cache: MutableMap<Long, ActiveTask> = TaskResume.decode(runCatching { file.readText() }.getOrNull()).associateBy { it.chatId }.toMutableMap()

    fun all(): List<ActiveTask> = synchronized(lock) { cache.values.toList() }
    fun get(chatId: Long): ActiveTask? = synchronized(lock) { cache[chatId] }
    fun put(t: ActiveTask) = synchronized(lock) { cache[t.chatId] = t; save() }
    fun update(chatId: Long, f: (ActiveTask) -> ActiveTask) = synchronized(lock) { cache[chatId]?.let { cache[chatId] = f(it); save() } }
    fun remove(chatId: Long) = synchronized(lock) { if (cache.remove(chatId) != null) save() }
    private fun save() { runCatching { file.parentFile?.mkdirs(); val tmp = File(file.path + ".tmp"); tmp.writeText(TaskResume.encode(cache.values)); tmp.renameTo(file) } }
}
