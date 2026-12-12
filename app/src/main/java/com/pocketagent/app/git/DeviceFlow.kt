package com.pocketagent.app.git

import com.pocketagent.app.data.AppJson
import com.pocketagent.app.llm.Http
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/** "Sign in with GitHub" without a client secret: OAuth 2.0 Device Authorization Grant (RFC 8628). */
class DeviceFlow(
    private val clientId: String = CLIENT_ID,
    private val scope: String = SCOPE,
    private val client: OkHttpClient = Http.client,
    private val baseUrl: String = "https://github.com",
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = System::currentTimeMillis,
) {
    data class Code(val deviceCode: String, val userCode: String, val verificationUri: String, val expiresIn: Int, val interval: Int)

    sealed class Poll {
        data object Pending : Poll()
        data class SlowDown(val interval: Int?) : Poll()
        data class Token(val token: String, val scope: String?, val refreshToken: String? = null, val expiresIn: Long? = null) : Poll()
        data object Expired : Poll()
        data object Denied : Poll()
        data class Failed(val message: String, val transient: Boolean = true) : Poll()
    }

    class DeviceFlowException(val reason: String, message: String) : Exception(message)

    private fun post(path: String, form: FormBody) = Request.Builder().url(baseUrl + path)
        .header("Accept", "application/json").header("User-Agent", "PocketAgent").post(form).build()

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    /** Step 1: request a device + user code. */
    suspend fun start(): Code {
        val form = FormBody.Builder().add("client_id", clientId).add("scope", scope).build()
        return Http.executeWith(client, post("/login/device/code", form)) { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw DeviceFlowException("http", "GitHub HTTP ${r.code}: ${body.take(300)}")
            val o = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: throw DeviceFlowException("parse", "Unexpected response from GitHub")
            o.s("error")?.let { throw DeviceFlowException(it, o.s("error_description") ?: it) }
            Code(o.s("device_code") ?: throw DeviceFlowException("parse", "device_code missing"),
                o.s("user_code") ?: throw DeviceFlowException("parse", "user_code missing"),
                o.s("verification_uri") ?: "https://github.com/login/device",
                o.i("expires_in") ?: 900, (o.i("interval") ?: 5).coerceAtLeast(1))
        }
    }

    /** Step 2 (one request). */
    suspend fun pollOnce(code: Code): Poll {
        val form = FormBody.Builder().add("client_id", clientId).add("device_code", code.deviceCode)
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code").build()
        return try {
            Http.executeWith(client, post("/login/oauth/access_token", form)) { r -> parsePoll(r.code, r.body?.string().orEmpty()) }
        } catch (e: java.io.IOException) { Poll.Failed(e.message ?: "network error") }
    }

    /**
     * Step 2 (loop): waits `interval` seconds between polls, adds 5 s on slow_down (or uses the interval GitHub sends),
     * stops on access_denied / expired_token / any other OAuth error / the local expiry deadline. Transient
     * network or parse errors are retried up to 3 times in a row. Returns the access token.
     */
    suspend fun await(code: Code, onPoll: (Poll) -> Unit = {}): String {
        var interval = code.interval
        val deadline = now() + code.expiresIn * 1000L
        var failures = 0
        while (true) {
            sleep(interval * 1000L)
            if (now() > deadline) throw DeviceFlowException("expired_token", "The code expired. Start again.")
            val p = pollOnce(code)
            onPoll(p)
            when (p) {
                is Poll.Token -> { if (p.refreshToken != null) issued[p.token] = p; return p.token }
                Poll.Pending -> failures = 0
                is Poll.SlowDown -> { failures = 0; interval = p.interval?.coerceAtLeast(interval + 1) ?: (interval + 5) }
                Poll.Expired -> throw DeviceFlowException("expired_token", "The code expired. Start again.")
                Poll.Denied -> throw DeviceFlowException("access_denied", "Access was denied on GitHub.")
                is Poll.Failed -> if (!p.transient || ++failures >= 3) throw DeviceFlowException("error", p.message)
            }
        }
    }

    /** v1.3.3: new access token for an expiring user token (grant_type=refresh_token). */
    suspend fun refresh(refreshToken: String): Poll.Token {
        val form = FormBody.Builder().add("client_id", clientId).add("grant_type", "refresh_token").add("refresh_token", refreshToken).build()
        return Http.executeWith(client, post("/login/oauth/access_token", form)) { r ->
            when (val p = parsePoll(r.code, r.body?.string().orEmpty())) {
                is Poll.Token -> p
                is Poll.Failed -> throw DeviceFlowException("refresh", p.message)
                else -> throw DeviceFlowException("refresh", "GitHub did not return a new token")
            }
        }
    }

    companion object {
        /** Tokens from the device flow that came with a refresh token (picked up when the account is saved). */
        val issued = java.util.concurrent.ConcurrentHashMap<String, Poll.Token>()

        /** OAuth App "Pocket Agent" (Device Flow enabled; public client, no secret). */
        const val CLIENT_ID = "Ov23liwiKbY2JcHHYg9d"
        const val SCOPE = "repo read:user user:email workflow"

        /** Maps a token-endpoint response to a poll state (pure; unit-tested). */
        fun parsePoll(httpCode: Int, body: String): Poll {
            val o = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return Poll.Failed("HTTP $httpCode: ${body.take(200)}")
            (o["access_token"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                return Poll.Token(it, (o["scope"] as? JsonPrimitive)?.contentOrNull, (o["refresh_token"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null },
                    (o["expires_in"] as? JsonPrimitive)?.let { e -> e.longOrNull ?: e.contentOrNull?.toLongOrNull() })
            }
            return when (val err = (o["error"] as? JsonPrimitive)?.contentOrNull) {
                "authorization_pending" -> Poll.Pending
                "slow_down" -> Poll.SlowDown((o["interval"] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() })
                "expired_token" -> Poll.Expired
                "access_denied" -> Poll.Denied
                null -> Poll.Failed("HTTP $httpCode: no token in response")
                else -> Poll.Failed((o["error_description"] as? JsonPrimitive)?.contentOrNull ?: err, transient = false)
            }
        }
    }
}

/**
 * v1.3.3: browser sign-ins that live in the app's scope instead of the sheet that started them. Before, polling ran in
 * the sheet's composition: leaving for the browser, a configuration change, the sheet being dismissed or the chat
 * list recycling the card cancelled it, so the approval on github.com was never picked up and the card stayed
 * pending ("it asked again"). Now the poll keeps running and hands the token to [start]'s onToken when GitHub approves.
 */
class DeviceFlowSessions(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val newFlow: () -> DeviceFlow = { DeviceFlow() },
) {
    data class State(val running: Boolean = false, val code: DeviceFlow.Code? = null, val error: String? = null, val done: Boolean = false)

    private val _states = kotlinx.coroutines.flow.MutableStateFlow<Map<String, State>>(emptyMap())
    val states: kotlinx.coroutines.flow.StateFlow<Map<String, State>> = _states
    private val jobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    private fun set(key: String, s: State) = _states.update { it + (key to s) }

    fun state(key: String): State = _states.value[key] ?: State()

    /**
     * Starts (or restarts) the sign-in for [key]. [onCode] runs once with the user code (copy it, open the browser);
     * [onToken] saves the token and returns an error text, or null when it worked.
     */
    fun start(key: String, onCode: (DeviceFlow.Code) -> Unit, onToken: suspend (String) -> String?) {
        jobs.remove(key)?.cancel()
        set(key, State(running = true))
        jobs[key] = scope.launch {
            try {
                val flow = newFlow()
                val c = flow.start()
                set(key, State(running = true, code = c))
                runCatching { onCode(c) }
                val token = flow.await(c)
                set(key, State(running = true))
                val err = onToken(token)
                set(key, if (err == null) State(done = true) else State(error = err))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { set(key, State(error = e.message ?: e.javaClass.simpleName)) }
            finally { coroutineContext[kotlinx.coroutines.Job]?.let { jobs.remove(key, it) } }
        }
    }

    fun cancel(key: String) { jobs.remove(key)?.cancel(); set(key, State()) }
}
