package com.pocketagent.app.agent

import com.pocketagent.app.data.AppJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** v1.4: an ask_user call — a question with 2–6 one-tap choices, optional free text, optional multi-select. */
data class AskUserRequest(val question: String, val options: List<String>, val allowFreeText: Boolean, val multiSelect: Boolean)

/** The user's answer: the chosen options (in option order) and/or a typed text. */
@Serializable
data class AskUserAnswer(val selected: List<String> = emptyList(), val text: String? = null) {
    val isEmpty get() = selected.isEmpty() && text.isNullOrBlank()
}

/** Pure helpers of the ask_user tool. Unit-tested. Message states: pending → answered | expired | cancelled. */
object AskUser {
    const val TOOL = "ask_user"
    const val MIN_OPTIONS = 2
    const val MAX_OPTIONS = 6
    const val MAX_QUESTION = 500
    const val MAX_OPTION = 80
    const val MAX_TEXT = 2000
    const val ANSWERED = "answered"
    const val EXPIRED = "expired"
    const val CANCELLED = "cancelled"
    /** First line of an answered result; the UI reads the answer back from the JSON after it. */
    private const val ANSWER_TAG = "<answer-json>"

    fun parse(argsJson: String?): Pair<AskUserRequest?, String?> {
        val o = runCatching { AppJson.parseToJsonElement(argsJson?.ifBlank { "{}" } ?: "{}").jsonObject }.getOrNull()
            ?: return null to "Invalid arguments: expected {question, options[2-6], allow_free_text, multi_select}."
        val q = (o["question"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (q.isNullOrEmpty()) return null to "question is required."
        if (q.length > MAX_QUESTION) return null to "question is too long (${q.length} chars); keep it under $MAX_QUESTION."
        val arr = o["options"] as? JsonArray ?: return null to "options is required: 2-6 short answer choices."
        val opts = arr.mapNotNull { e -> ((e as? JsonPrimitive)?.contentOrNull ?: ((e as? JsonObject)?.get("label") as? JsonPrimitive)?.contentOrNull)?.trim()?.replace(Regex("\\s+"), " ") }
            .filter { it.isNotEmpty() }.distinct()
        if (opts.size < MIN_OPTIONS || opts.size > MAX_OPTIONS) return null to "options must have $MIN_OPTIONS-$MAX_OPTIONS distinct, non-empty choices (got ${opts.size})."
        opts.firstOrNull { it.length > MAX_OPTION }?.let { return null to "Option too long: '${it.take(40)}…'; keep each choice under $MAX_OPTION chars." }
        fun flag(vararg k: String, def: Boolean) = k.firstNotNullOfOrNull { (o[it] as? JsonPrimitive)?.booleanOrNull } ?: def
        return AskUserRequest(q, opts, flag("allow_free_text", "allowFreeText", def = true), flag("multi_select", "multiSelect", def = false)) to null
    }

    /** Checks an answer against the request: known options only, one option unless multi_select, text only when allowed. */
    fun validate(req: AskUserRequest, a: AskUserAnswer): AskUserAnswer? {
        val sel = req.options.filter { it in a.selected }
        if (sel.size != a.selected.distinct().size) return null
        if (!req.multiSelect && sel.size > 1) return null
        val text = a.text?.trim()?.take(MAX_TEXT)?.ifEmpty { null }?.takeIf { req.allowFreeText }
        if (a.text?.isNotBlank() == true && !req.allowFreeText) return null
        val out = AskUserAnswer(sel, text)
        return if (out.isEmpty) null else out
    }

    /** The tool result the model gets (and what the card shows after answering). */
    fun result(req: AskUserRequest, a: AskUserAnswer): String = buildString {
        append(ANSWER_TAG).append(AppJson.encodeToString(AskUserAnswer.serializer(), a)).append('\n')
        append("The user answered the question “").append(req.question.take(200)).append("”: ")
        when {
            a.selected.isEmpty() -> append("(no option chosen)")
            a.selected.size == 1 -> append(a.selected[0])
            else -> append(a.selected.joinToString("; "))
        }
        a.text?.let { append("\nThe user also wrote: ").append(it) }
        append("\nContinue the task using this answer.")
    }

    fun expired(minutes: Long): String =
        "No answer within $minutes min — the question expired. Continue with your best judgement and state the assumption you made, " +
            "or end your turn by asking the question in plain text."

    const val CANCELLED_TEXT = "The run stopped before the user answered this question."
    const val SUBAGENT_TEXT = "Sub-agents cannot ask the user questions. Decide yourself and mention open questions in your summary."
    const val ASK_MODE_TEXT = "ask_user is available in Plan and Agent modes only."

    /** The answer stored in an answered result (null for pending / expired / cancelled). */
    fun answerOf(content: String?): AskUserAnswer? {
        if (content == null || !content.startsWith(ANSWER_TAG)) return null
        return runCatching { AppJson.decodeFromString(AskUserAnswer.serializer(), content.removePrefix(ANSWER_TAG).lineSequence().first()) }.getOrNull()
    }

    /** The model-facing text without the UI tag line (the tag stays in the stored message for the card). */
    fun forModel(content: String): String = if (content.startsWith(ANSWER_TAG)) content.substringAfter('\n') else content
}

/**
 * Waiting questions: message id → deferred answer. The run awaits with a timeout (like approvals); the card, a
 * notification or a restored chat answers. Pure coroutine logic, unit-tested.
 */
class QuestionBroker {
    sealed class Outcome {
        data class Answered(val answer: AskUserAnswer) : Outcome()
        object TimedOut : Outcome()
    }

    private val waiting = java.util.concurrent.ConcurrentHashMap<Long, CompletableDeferred<AskUserAnswer>>()

    fun open(id: Long): CompletableDeferred<AskUserAnswer> = waiting.getOrPut(id) { CompletableDeferred() }
    fun isWaiting(id: Long) = waiting[id]?.isActive == true
    fun ids(): Set<Long> = waiting.keys.toSet()

    /** Delivers an answer; false when nobody waits for [id] (already answered, expired or the run is gone). */
    fun answer(id: Long, a: AskUserAnswer): Boolean = waiting[id]?.complete(a) == true

    fun close(id: Long) { waiting.remove(id)?.cancel() }

    suspend fun await(id: Long, timeoutMs: Long): Outcome {
        val d = open(id)
        return try {
            withTimeoutOrNull(timeoutMs) { d.await() }?.let { Outcome.Answered(it) } ?: Outcome.TimedOut
        } finally { waiting.remove(id, d) }
    }
}
