package com.pocketagent.app.util

import com.pocketagent.app.llm.LlmException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * v1.2 (flaky mobile/VPN networks): classifies failures of LLM/tool HTTP calls and retries transient ones with
 * exponential backoff + jitter (2 s, 4 s, 8 s, 16 s, 30 s, 30 s… within a ~5 min budget, Retry-After honoured).
 * While the phone has no validated network the wait does not count against the budget. Unit-tested in NetTest.
 */
object NetRetry {
    enum class Kind { TRANSIENT, OFFLINE, FATAL }

    const val BUDGET_MS = 5 * 60_000L
    /** v1.4 batch 3: model / provider calls retry for about a minute, then the original error is shown as before. */
    const val MODEL_BUDGET_MS = 60_000L
    private const val BASE_MS = 2_000L
    private const val CAP_MS = 30_000L

    fun classify(e: Throwable): Kind {
        if (e is CancellationException && e !is InterruptedIOException) return Kind.FATAL
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth < 6) {
            when (t) {
                is UnknownHostException -> return Kind.OFFLINE
                is NoRouteToHostException -> return Kind.OFFLINE
                is ConnectException, is SocketTimeoutException, is SSLException, is SocketException -> return Kind.TRANSIENT
                is LlmException -> return when {
                    // v1.4 batch 3: a context that is too long never gets better by retrying, whatever status it came with
                    isContextLength(t.message) -> Kind.FATAL
                    t.code == null -> if (looksTransient(t.message)) Kind.TRANSIENT else Kind.FATAL
                    t.code == 408 || t.code == 425 || t.code == 429 || t.code in 500..599 -> if (t.code == 429 && com.pocketagent.app.llm.Pricing.isQuotaError(t.message)) Kind.FATAL else Kind.TRANSIENT
                    else -> Kind.FATAL
                }
                is InterruptedIOException, is IOException -> return Kind.TRANSIENT   // stream dropped mid-response, "unexpected end of stream"
            }
            t = t.cause; depth++
        }
        return Kind.FATAL
    }

    private fun looksTransient(m: String?): Boolean {
        val s = m?.lowercase() ?: return false
        return listOf("unable to resolve host", "failed to connect", "timeout", "timed out", "connection reset", "connection abort",
            "unexpected end of stream", "stream was reset", "broken pipe", "network is unreachable", "overloaded",
            // v1.4 batch 3: provider errors that arrive as a streamed error chunk without an HTTP status
            "provider_unavailable", "model failed to generate", "server_error", "internal server error", "internal_error", "bad gateway",
            "service unavailable", "service_unavailable", "gateway timeout", "upstream", "rate limit", "rate_limit", "temporarily unavailable", "try again later").any { it in s }
    }

    /** "context length exceeded", "maximum context length", "prompt is too long", "too many tokens"… (never retried). */
    fun isContextLength(m: String?): Boolean {
        val s = m?.lowercase() ?: return false
        return listOf("context_length", "context length", "maximum context", "context window", "prompt is too long", "too many tokens",
            "input is too long", "reduce the length", "max_tokens_exceeded", "request too large", "prompt too long").any { it in s }
    }

    /** Delay before retry number [attempt] (1-based), before jitter. */
    fun baseDelay(attempt: Int): Long = (BASE_MS shl (attempt - 1).coerceIn(0, 10)).coerceAtMost(CAP_MS)

    /** With ±20 % jitter ([rnd] in 0..1); a server's Retry-After (seconds) wins when it is longer (capped at 2 min). */
    fun delayFor(attempt: Int, rnd: Double, retryAfterSec: Long? = null): Long {
        val b = baseDelay(attempt)
        val j = (b * (0.8 + 0.4 * rnd)).toLong()
        val ra = retryAfterSec?.takeIf { it > 0 }?.let { minOf(it, 120) * 1000 } ?: 0
        return maxOf(j, ra)
    }

    /** The planned schedule without jitter, within [budgetMs] (for tests and the UI). */
    fun schedule(budgetMs: Long = BUDGET_MS): List<Long> {
        val out = ArrayList<Long>(); var total = 0L; var a = 1
        while (true) { val d = baseDelay(a); if (total + d > budgetMs) break; out += d; total += d; a++ }
        return out
    }

    class Exhausted(val attempts: Int, cause: Throwable) : IOException("Network unavailable after $attempts attempts: ${cause.message}", cause)

    interface Hooks {
        /** true when the phone has a validated network (default: assume yes). */
        fun online(): Boolean = true
        /** Suspends until a validated network is back. */
        suspend fun awaitOnline() {}
        /** Called before each wait: offline=true → waiting for a network, else retrying in [delayMs]. */
        fun waiting(attempt: Int, delayMs: Long, offline: Boolean, error: Throwable) {}
        fun resumed() {}
        fun now(): Long = System.currentTimeMillis()
        suspend fun sleep(ms: Long) = delay(ms)
        fun random(): Double = Math.random()
    }

    /** Runs [block], retrying transient failures. Throws [Exhausted] when the budget is used up, the original error when fatal. */
    suspend fun <T> run(hooks: Hooks = object : Hooks {}, budgetMs: Long = BUDGET_MS, block: suspend (attempt: Int) -> T): T {
        var attempt = 0
        var spent = 0L
        while (true) {
            attempt++
            try {
                val r = block(attempt)
                if (attempt > 1) hooks.resumed()
                return r
            } catch (e: Throwable) {
                if (e is CancellationException && e !is InterruptedIOException) throw e
                val kind = classify(e)
                if (kind == Kind.FATAL) throw e
                if (kind == Kind.OFFLINE || !hooks.online()) {
                    if (!hooks.online()) {
                        // no network at all: wait for it (does not use the budget), then try again
                        hooks.waiting(attempt, 0, true, e)
                        hooks.awaitOnline()
                        continue
                    }
                }
                val d = delayFor(attempt, hooks.random(), (e as? LlmException)?.retryAfterSec)
                // v1.4 batch 3: a provider / HTTP error that is still failing is shown as itself (raw text, as before); a dead network as Exhausted
                if (spent + d > budgetMs) throw if (e is LlmException || e.cause is LlmException) e else Exhausted(attempt, e)
                hooks.waiting(attempt, d, false, e)
                val t0 = hooks.now(); hooks.sleep(d); spent += maxOf(d, hooks.now() - t0)
            }
        }
    }
}
