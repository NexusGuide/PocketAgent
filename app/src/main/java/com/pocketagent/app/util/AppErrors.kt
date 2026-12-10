package com.pocketagent.app.util

import kotlinx.coroutines.CoroutineExceptionHandler
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v1.2 hotfix: errors that escape a background coroutine are written to the crash folder as "nonfatal-…" logs instead
 * of killing the app (an uncaught exception in a SupervisorJob scope otherwise reaches the thread's handler = crash).
 */
object AppErrors {
    @Volatile var dir: File? = null
    @Volatile var header: String = ""

    val handler = CoroutineExceptionHandler { ctx, e -> log("coroutine ${ctx[kotlinx.coroutines.CoroutineName]?.name ?: ""}".trim(), e) }

    fun stackTrace(e: Throwable): String = java.io.StringWriter().also { e.printStackTrace(java.io.PrintWriter(it)) }.toString()

    fun log(where: String, e: Throwable, fatal: Boolean = false) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val ts = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
            File(d, (if (fatal) "crash-" else "nonfatal-") + ts + ".txt").writeText(buildString {
                appendLine(header)
                appendLine("Where: $where")
                appendLine("Time: $ts"); appendLine()
                append(stackTrace(e))
            })
            d.listFiles()?.sortedByDescending { it.lastModified() }?.drop(30)?.forEach { it.delete() }
        } catch (_: Throwable) {}
    }
}
