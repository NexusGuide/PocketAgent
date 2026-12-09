package com.pocketagent.app.llm

import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * Executes a blocking call on IO and cancels the underlying socket when the coroutine is cancelled
     * (so the Stop button interrupts a stream immediately).
     */
    suspend fun <T> execute(request: Request, block: suspend (Response) -> T): T = executeWith(client, request, block)

    suspend fun <T> executeWith(c: OkHttpClient, request: Request, block: suspend (Response) -> T): T = coroutineScope {
        val call: Call = c.newCall(request)
        val watcher = launch { try { awaitCancellation() } finally { call.cancel() } }
        try {
            withContext(Dispatchers.IO) { call.execute().use { block(it) } }
        } finally {
            watcher.cancel()
        }
    }

    /** Reads an SSE body, invoking [onData] for each `data:` payload (and event name). */
    suspend fun readSse(resp: Response, onData: suspend (event: String?, data: String) -> Unit) {
        val src = resp.body!!.source()
        var event: String? = null
        val data = StringBuilder()
        while (true) {
            currentCoroutineContext().ensureActive()
            val line = src.readUtf8Line() ?: break
            when {
                line.isEmpty() -> {
                    if (data.isNotEmpty()) onData(event, data.toString())
                    data.setLength(0); event = null
                }
                line.startsWith(":") -> {}
                line.startsWith("event:") -> event = line.substring(6).trim()
                line.startsWith("data:") -> {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(line.substring(5).trimStart())
                }
            }
        }
        if (data.isNotEmpty()) onData(event, data.toString())
    }

    fun errorText(resp: Response): String {
        val body = try { resp.body?.string()?.take(1500) } catch (e: Exception) { null }
        return "HTTP ${resp.code}: ${body ?: resp.message}"
    }
}
