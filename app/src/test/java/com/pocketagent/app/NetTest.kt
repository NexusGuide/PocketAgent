package com.pocketagent.app

import com.pocketagent.app.llm.LlmException
import com.pocketagent.app.util.NetRetry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class NetTest {
    @Test fun classifier() {
        assertEquals(NetRetry.Kind.OFFLINE, NetRetry.classify(UnknownHostException("Unable to resolve host \"openrouter.ai\": No address associated with hostname")))
        assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(SocketTimeoutException("failed to connect to openrouter.ai/1.2.3.4 (port 443) after 30000ms")))
        assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(ConnectException("refused")))
        assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(SSLHandshakeException("connection reset")))
        assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(IOException("unexpected end of stream")))
        assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(RuntimeException("wrap", SocketTimeoutException())))
        assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(LlmException("HTTP 503: overloaded", 503)))
        assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(LlmException("HTTP 429: slow down", 429, 7)))
        assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(LlmException("HTTP 408", 408)))
        assertEquals(NetRetry.Kind.FATAL, NetRetry.classify(LlmException("HTTP 401: bad key", 401)))
        assertEquals(NetRetry.Kind.FATAL, NetRetry.classify(LlmException("HTTP 402: Insufficient Balance", 402)))
        assertEquals(NetRetry.Kind.FATAL, NetRetry.classify(LlmException("HTTP 429: You exceeded your current quota", 429)))
        assertEquals(NetRetry.Kind.FATAL, NetRetry.classify(IllegalStateException("bug")))
        assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(LlmException("stream was reset: CANCEL")))
    }

    @Test fun backoffSchedule() {
        assertEquals(listOf(2000L, 4000L, 8000L, 16000L, 30000L, 30000L), (1..6).map { NetRetry.baseDelay(it) })
        val s = NetRetry.schedule()
        assertTrue(s.sum() <= NetRetry.BUDGET_MS)
        assertTrue(s.size >= 10)
        // jitter stays within ±20 %
        assertEquals(1600L, NetRetry.delayFor(1, 0.0)); assertEquals(2400L, NetRetry.delayFor(1, 1.0))
        // Retry-After wins when longer, capped at 2 min
        assertEquals(45_000L, NetRetry.delayFor(1, 0.5, 45)); assertEquals(120_000L, NetRetry.delayFor(1, 0.5, 9999))
    }

    private class FakeHooks(var isOnline: Boolean = true) : NetRetry.Hooks {
        var clock = 0L; val waits = mutableListOf<Pair<Long, Boolean>>(); var resumed = 0; var awaited = 0
        override fun online() = isOnline
        override suspend fun awaitOnline() { awaited++; isOnline = true }
        override fun waiting(attempt: Int, delayMs: Long, offline: Boolean, error: Throwable) { waits += delayMs to offline }
        override fun resumed() { resumed++ }
        override fun now() = clock
        override suspend fun sleep(ms: Long) { clock += ms }
        override fun random() = 0.5
    }

    @Test fun retriesThenSucceeds() = runBlocking {
        val h = FakeHooks()
        var calls = 0
        val r = NetRetry.run(h) { calls++; if (calls < 4) throw SocketTimeoutException("t"); "ok" }
        assertEquals("ok", r); assertEquals(4, calls); assertEquals(listOf(2000L, 4000L, 8000L), h.waits.map { it.first }); assertEquals(1, h.resumed)
    }

    @Test fun offlineWaitsWithoutUsingBudget() = runBlocking {
        val h = FakeHooks(isOnline = false)
        var calls = 0
        val r = NetRetry.run(h, budgetMs = 1000) { calls++; if (calls == 1) throw UnknownHostException("x"); 42 }
        assertEquals(42, r); assertEquals(1, h.awaited); assertTrue(h.waits.single().second)
    }

    @Test fun budgetExhaustedAndFatalPassThrough() = runBlocking {
        val h = FakeHooks()
        try { NetRetry.run(h, budgetMs = 10_000) { throw ConnectException("down") }; fail() } catch (e: NetRetry.Exhausted) { assertEquals(3, e.attempts) }
        try { NetRetry.run(h) { throw LlmException("HTTP 401", 401) }; fail() } catch (e: LlmException) { assertEquals(401, e.code) }
    }
}
