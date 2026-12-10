package com.pocketagent.app.mcp

import com.pocketagent.app.data.AppJson
import com.pocketagent.app.llm.Http
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * MCP authorization (spec 2025-06-18): OAuth 2.1 + PKCE with Protected Resource Metadata (RFC 9728),
 * Authorization Server Metadata (RFC 8414) and Dynamic Client Registration (RFC 7591).
 * The browser redirects back to [REDIRECT_URI] (intent filter on MainActivity).
 */
object McpOAuth {
    const val REDIRECT_URI = "pocketagent://oauth/callback"

    @Serializable
    data class Session(val serverId: String, val state: String, val verifier: String, val tokenEndpoint: String, val clientId: String,
                       val clientSecret: String? = null, val resource: String, val redirectUri: String = REDIRECT_URI)

    data class AuthServer(val issuer: String, val authorizationEndpoint: String, val tokenEndpoint: String, val registrationEndpoint: String?, val scopes: List<String>)

    data class Tokens(val accessToken: String, val refreshToken: String?, val expiresIn: Long?, val tokenType: String)

    private val rnd = SecureRandom()
    private fun b64url(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    fun newVerifier(): String = b64url(ByteArray(48).also { rnd.nextBytes(it) })
    fun newState(): String = b64url(ByteArray(16).also { rnd.nextBytes(it) })
    /** S256 code challenge (RFC 7636). */
    fun challenge(verifier: String): String = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    /** Canonical resource URI of an MCP server (scheme+host+port+path, no query/fragment, no trailing slash). */
    fun resourceOf(serverUrl: String): String {
        val u = serverUrl.toHttpUrl()
        val port = if ((u.scheme == "https" && u.port == 443) || (u.scheme == "http" && u.port == 80)) "" else ":${u.port}"
        return "${u.scheme}://${u.host}$port${u.encodedPath}".trimEnd('/')
    }

    /** resource_metadata URL from a WWW-Authenticate header (`Bearer resource_metadata="…"`). */
    fun resourceMetadataFrom(wwwAuthenticate: String?): String? = wwwAuthenticate?.let { Regex("resource_metadata=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }

    /** Well-known locations to try for the protected-resource metadata. */
    fun protectedResourceCandidates(serverUrl: String): List<String> {
        val u = serverUrl.toHttpUrl()
        val origin = "${u.scheme}://${u.host}" + (if ((u.scheme == "https" && u.port == 443) || (u.scheme == "http" && u.port == 80)) "" else ":${u.port}")
        val path = u.encodedPath.trimEnd('/')
        return listOfNotNull(if (path.isNotEmpty()) "$origin/.well-known/oauth-protected-resource$path" else null, "$origin/.well-known/oauth-protected-resource").distinct()
    }

    fun authServerMetadataCandidates(issuer: String): List<String> {
        val u = issuer.toHttpUrl()
        val origin = "${u.scheme}://${u.host}" + (if ((u.scheme == "https" && u.port == 443) || (u.scheme == "http" && u.port == 80)) "" else ":${u.port}")
        val path = u.encodedPath.trimEnd('/')
        return if (path.isEmpty()) listOf("$origin/.well-known/oauth-authorization-server", "$origin/.well-known/openid-configuration")
        else listOf("$origin/.well-known/oauth-authorization-server$path", "$origin/.well-known/openid-configuration$path", "$origin$path/.well-known/openid-configuration")
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    fun parseProtectedResource(json: String): List<String> =
        (AppJson.parseToJsonElement(json).jsonObject["authorization_servers"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

    fun parseAuthServer(json: String): AuthServer {
        val o = AppJson.parseToJsonElement(json).jsonObject
        return AuthServer(o.s("issuer") ?: "", o.s("authorization_endpoint") ?: error("no authorization_endpoint"), o.s("token_endpoint") ?: error("no token_endpoint"),
            o.s("registration_endpoint"), (o["scopes_supported"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList())
    }

    fun registrationBody(clientName: String = "Pocket Agent", redirect: String = REDIRECT_URI) = buildJsonObject {
        put("client_name", clientName)
        putJsonArray("redirect_uris") { add(redirect) }
        putJsonArray("grant_types") { add("authorization_code"); add("refresh_token") }
        putJsonArray("response_types") { add("code") }
        put("token_endpoint_auth_method", "none")
    }

    fun parseRegistration(json: String): Pair<String, String?> {
        val o = AppJson.parseToJsonElement(json).jsonObject
        return (o.s("client_id") ?: error("registration returned no client_id")) to o.s("client_secret")
    }

    fun authorizeUrl(a: AuthServer, clientId: String, challenge: String, state: String, resource: String, redirect: String = REDIRECT_URI, scope: String? = null): String {
        val b = a.authorizationEndpoint.toHttpUrl().newBuilder()
            .addQueryParameter("response_type", "code").addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", redirect).addQueryParameter("code_challenge", challenge)
            .addQueryParameter("code_challenge_method", "S256").addQueryParameter("state", state)
            .addQueryParameter("resource", resource)
        if (!scope.isNullOrBlank()) b.addQueryParameter("scope", scope)
        return b.build().toString()
    }

    fun parseTokens(json: String): Tokens {
        val o = AppJson.parseToJsonElement(json).jsonObject
        o.s("error")?.let { error("OAuth error: $it ${o.s("error_description") ?: ""}".trim()) }
        return Tokens(o.s("access_token") ?: error("no access_token"), o.s("refresh_token"), (o["expires_in"] as? JsonPrimitive)?.longOrNull, o.s("token_type") ?: "Bearer")
    }

    /** Parses the redirect `pocketagent://oauth/callback?code=…&state=…` → (code, state) or throws with the server's error. */
    fun parseCallback(uri: String): Pair<String, String> {
        val q = uri.substringAfter('?', "")
        val m = q.split('&').filter { it.contains('=') }.associate { java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        m["error"]?.let { error("Authorization failed: $it ${m["error_description"] ?: ""}".trim()) }
        return (m["code"] ?: error("No code in callback")) to (m["state"] ?: "")
    }

    // ------------------------------------------------------------------ network

    private suspend fun getJson(url: String): String? = runCatching {
        Http.execute(Request.Builder().url(url).header("Accept", "application/json").header("MCP-Protocol-Version", JsonRpc.PROTOCOL_VERSION).get().build()) { r ->
            if (r.isSuccessful) r.body?.string() else null
        }
    }.getOrNull()

    /** Probes the server; returns the WWW-Authenticate header when it answers 401. */
    suspend fun probe(serverUrl: String): String? = runCatching {
        val body = AppJson.encodeToString(JsonObject.serializer(), JsonRpc.request(0, "initialize", JsonRpc.initializeParams()))
        Http.execute(Request.Builder().url(serverUrl).header("Accept", "application/json, text/event-stream").post(body.toRequestBody("application/json".toMediaType())).build()) { r ->
            if (r.code == 401) (r.header("WWW-Authenticate") ?: "") else null
        }
    }.getOrNull()

    suspend fun discover(serverUrl: String): AuthServer {
        val www = probe(serverUrl)
        val prmUrls = listOfNotNull(resourceMetadataFrom(www)) + protectedResourceCandidates(serverUrl)
        var issuers: List<String> = emptyList()
        for (u in prmUrls) { val j = getJson(u) ?: continue; issuers = runCatching { parseProtectedResource(j) }.getOrDefault(emptyList()); if (issuers.isNotEmpty()) break }
        // Older servers (2025-03-26): the MCP server origin is itself the authorization server.
        val issuer = issuers.firstOrNull() ?: serverUrl.toHttpUrl().let { "${it.scheme}://${it.host}" + (if (it.port == 443 || it.port == 80) "" else ":${it.port}") }
        for (u in authServerMetadataCandidates(issuer)) { val j = getJson(u) ?: continue; return runCatching { parseAuthServer(j) }.getOrNull() ?: continue }
        error("This MCP server did not publish OAuth metadata. Use a token (Authorization header) instead.")
    }

    suspend fun register(a: AuthServer): Pair<String, String?> {
        val ep = a.registrationEndpoint ?: error("The authorization server does not support dynamic client registration; paste a token instead.")
        return Http.execute(Request.Builder().url(ep).post(AppJson.encodeToString(JsonObject.serializer(), registrationBody()).toRequestBody("application/json".toMediaType())).build()) { r ->
            val b = r.body?.string() ?: ""
            if (!r.isSuccessful) error("Client registration failed: HTTP ${r.code} ${b.take(200)}")
            parseRegistration(b)
        }
    }

    suspend fun exchange(s: Session, code: String): Tokens {
        val form = FormBody.Builder().add("grant_type", "authorization_code").add("code", code).add("redirect_uri", s.redirectUri)
            .add("client_id", s.clientId).add("code_verifier", s.verifier).add("resource", s.resource)
        s.clientSecret?.let { form.add("client_secret", it) }
        return Http.execute(Request.Builder().url(s.tokenEndpoint).header("Accept", "application/json").post(form.build()).build()) { r -> parseTokens(r.body?.string() ?: "{}") }
    }

    suspend fun refresh(tokenEndpoint: String, clientId: String, refreshToken: String, resource: String): Tokens {
        val form = FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refreshToken).add("client_id", clientId).add("resource", resource).build()
        return Http.execute(Request.Builder().url(tokenEndpoint).header("Accept", "application/json").post(form).build()) { r -> parseTokens(r.body?.string() ?: "{}") }
    }
}
