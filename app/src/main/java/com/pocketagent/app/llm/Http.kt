package com.pocketagent.app.llm

import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

object Http {
    @Volatile var client: OkHttpClient = build(20, 120)
        private set

    private fun build(connectSec: Int, readSec: Int): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(connectSec.coerceIn(5, 120).toLong(), TimeUnit.SECONDS)
        .readTimeout(readSec.coerceIn(15, 600).toLong(), TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        // v1.3.4 (LLM-04): OkHttp's silent retry could re-send a POST (an LLM call, a tool) on a stale pooled connection;
        // retries are explicit now: setup failures for every method, other IO errors only for idempotent GET/HEAD.
        .retryOnConnectionFailure(false)
        .addInterceptor(ConnectRetryInterceptor())
        .build()

    /** v1.2: timeouts from Settings → Network (defaults connect 20 s, read 120 s). */
    fun configure(connectSec: Int, readSec: Int) { client = build(connectSec, readSec) }

    /**
     * Retries a request whose connection could not be set up (DNS failure, refused, TLS handshake reset — nothing was sent),
     * and idempotent GET/HEAD on 429/502/503/504, up to 3 times with 2/4/8 s backoff. Longer outages are handled by the agent loop.
     */
    class ConnectRetryInterceptor : okhttp3.Interceptor {
        override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
            val req = chain.request()
            var attempt = 0
            while (true) {
                attempt++
                try {
                    val resp = chain.proceed(req)
                    if (attempt <= 3 && (req.method == "GET" || req.method == "HEAD") && resp.code in setOf(429, 502, 503, 504)) {
                        resp.close(); Thread.sleep(2000L shl (attempt - 1)); continue
                    }
                    return resp
                } catch (e: java.io.IOException) {
                    val setup = e is java.net.UnknownHostException || e is java.net.ConnectException || e is javax.net.ssl.SSLHandshakeException
                    val idempotent = req.method == "GET" || req.method == "HEAD"
                    if (e is GuardException || !(setup || (idempotent && attempt == 1)) || attempt > 3 || chain.call().isCanceled()) throw e
                    try { Thread.sleep(2000L shl (attempt - 1)) } catch (ie: InterruptedException) { throw e }
                }
            }
        }
    }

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

    // ------------------------------------------------------------------ v1.3.4: response cap + private-network guard

    const val MAX_BODY = 2_000_000L

    /** The body as text, at most [max] bytes (never the whole stream into memory); second = it was cut. */
    fun readLimited(r: Response, max: Long = MAX_BODY): Pair<String, Boolean> {
        val body = r.body ?: return "" to false
        val src = body.source()
        val more = src.request(max + 1)
        val n = minOf(src.buffer.size, max)
        val cs = body.contentType()?.charset() ?: Charsets.UTF_8
        return src.buffer.readString(n, cs) to more
    }

    fun textLimited(r: Response, max: Long = MAX_BODY): String = readLimited(r, max).let { (t, cut) -> if (cut) "$t\n...[response cut at ${max / 1000} KB]" else t }

    /** Thrown when an agent request would reach a private / loopback address the user did not approve. */
    class GuardException(msg: String) : java.io.IOException(msg)

    /** Request tag: the user approved private-network access for this request. */
    object AllowPrivate

    /**
     * Checks the address actually connected to (every hop, also redirects; immune to DNS rebinding). With an HTTP proxy the
     * target address is unknown here: the DNS pre-check in the tool covers that case.
     */
    class PrivateNetInterceptor : okhttp3.Interceptor {
        override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
            val req = chain.request()
            val route = chain.connection()?.route()
            if (req.tag(AllowPrivate::class.java) == null && route != null && route.proxy.type() == java.net.Proxy.Type.DIRECT) {
                val a = route.socketAddress.address
                if (a != null && com.pocketagent.app.util.NetGuard.isPrivate(a))
                    throw GuardException("Blocked: ${req.url.host} is a private / local network address (${a.hostAddress}). The user must approve local network access.")
            }
            if (req.tag(AllowPrivate::class.java) == null && com.pocketagent.app.util.NetGuard.hostLooksPrivate(req.url.host))
                throw GuardException("Blocked: ${req.url.host} is a private / local network address. The user must approve local network access.")
            return chain.proceed(req)
        }
    }

    @Volatile private var guardedFor: OkHttpClient? = null
    @Volatile private var guarded: OkHttpClient? = null
    fun guardedClient(): OkHttpClient {
        val base = client
        if (guardedFor === base) guarded?.let { return it }
        return base.newBuilder().addNetworkInterceptor(PrivateNetInterceptor()).build().also { guarded = it; guardedFor = base }
    }

    /** For agent tools (fetch_url, web_fetch, http_request): private addresses only with [allowPrivate] (approved). */
    suspend fun <T> executeGuarded(request: Request, allowPrivate: Boolean, block: suspend (Response) -> T): T =
        executeWith(guardedClient(), if (allowPrivate) request.newBuilder().tag(AllowPrivate::class.java, AllowPrivate).build() else request, block)

    /** Reads an SSE body, invoking [onData] for each `data:` payload (and event name). */
    suspend fun readSse(resp: Response, onData: suspend (event: String?, data: String) -> Unit) {
        readSseUntil(resp) { e, d -> onData(e, d); false }
    }

    /** Like [readSse], but stops as soon as [onData] returns true (v1.3.4 MCP-01: do not wait for an open stream to end). */
    suspend fun readSseUntil(resp: Response, onData: suspend (event: String?, data: String) -> Boolean) {
        val src = resp.body?.source() ?: return
        var event: String? = null
        val data = StringBuilder()
        while (true) {
            currentCoroutineContext().ensureActive()
            val line = src.readUtf8Line() ?: break
            when {
                line.isEmpty() -> {
                    if (data.isNotEmpty() && onData(event, data.toString())) return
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

    /** An HTTP error as an [LlmException] with its status code and Retry-After (for the retry logic). */
    fun httpError(resp: Response): LlmException =
        LlmException(errorText(resp), resp.code, resp.header("Retry-After")?.trim()?.toLongOrNull())

    fun errorText(resp: Response): String {
        val body = try { resp.body?.string()?.take(1500) } catch (e: Exception) { null }
        return "HTTP ${resp.code}: ${body ?: resp.message}"
    }
}
