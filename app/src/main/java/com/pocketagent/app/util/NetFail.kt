package com.pocketagent.app.util

/** v1.2: a run that failed because of the network ends with a system note "⚠ net:<raw error>" → shown as a friendly Retry card. */
object NetFail {
    const val PREFIX = "net:"
    fun isNet(error: String?): Boolean = error?.trim()?.startsWith(PREFIX) == true
    fun raw(error: String): String = error.trim().removePrefix(PREFIX).trim()
}
