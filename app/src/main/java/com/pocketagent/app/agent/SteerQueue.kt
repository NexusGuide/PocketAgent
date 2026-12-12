package com.pocketagent.app.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * v1.4 steering: messages sent while the agent runs (from the composer or a notification reply) wait here and are
 * injected as user messages before the agent's next step. [pending] drives the "queued" bubbles in the chat.
 * Pure (no Android), unit-tested.
 */
class SteerQueue {
    data class Item(val id: Long, val text: String, val at: Long = System.currentTimeMillis())

    private val seq = java.util.concurrent.atomic.AtomicLong(0)
    private val _pending = MutableStateFlow<Map<Long, List<Item>>>(emptyMap())
    val pending: StateFlow<Map<Long, List<Item>>> = _pending

    /** Queues [text] for [chatId]; returns the item (null for blank text). */
    fun add(chatId: Long, text: String): Item? {
        val t = text.trim(); if (t.isEmpty()) return null
        val item = Item(seq.incrementAndGet(), t)
        _pending.update { m -> m + (chatId to (m[chatId].orEmpty() + item)) }
        return item
    }

    /** Removes one queued message before it was delivered (× on the bubble). */
    fun remove(chatId: Long, itemId: Long): Item? {
        var removed: Item? = null
        _pending.update { m ->
            val l = m[chatId].orEmpty(); removed = l.firstOrNull { it.id == itemId }
            val rest = l.filterNot { it.id == itemId }
            if (rest.isEmpty()) m - chatId else m + (chatId to rest)
        }
        return removed
    }

    /** Takes everything queued for [chatId] (in order) — called at the start of each agent step. */
    fun drain(chatId: Long): List<String> {
        var out: List<Item> = emptyList()
        _pending.update { m -> out = m[chatId].orEmpty(); m - chatId }
        return out.map { it.text }
    }

    fun has(chatId: Long) = _pending.value[chatId].orEmpty().isNotEmpty()

    /**
     * What happens to messages still queued when a run ends: a finished / failed run sends them as the next message
     * (they were meant for the agent); a run the user stopped gives them back to the composer instead of starting again.
     */
    enum class Leftover { SEND, BACK_TO_COMPOSER, NONE }
    fun leftoverAction(chatId: Long, outcome: String): Leftover = when {
        !has(chatId) -> Leftover.NONE
        outcome == "stopped" -> Leftover.BACK_TO_COMPOSER
        else -> Leftover.SEND
    }

    companion object {
        /** Several queued messages become one user message (one turn), separated by blank lines. */
        fun join(texts: List<String>): String = texts.joinToString("\n\n")
    }
}
