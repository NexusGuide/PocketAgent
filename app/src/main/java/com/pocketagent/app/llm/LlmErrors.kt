package com.pocketagent.app.llm

import kotlinx.serialization.json.*

/**
 * v1.4 batch 3: an error chunk inside a streamed answer (OpenAI-compatible `{"error":{…}}`, OpenRouter
 * `{"code":502,"message":"The model failed to generate a response","type":"provider_unavailable"}`, Anthropic
 * `{"type":"overloaded_error",…}`) becomes an [LlmException] with the raw text unchanged and a status code read from it,
 * so the retry logic treats it like the same HTTP error (5xx / 408 / 429 retried, 4xx not).
 */
object LlmErrors {
    private val anthropicTypes = mapOf(
        "overloaded_error" to 529, "api_error" to 500, "rate_limit_error" to 429, "timeout_error" to 504,
        "invalid_request_error" to 400, "authentication_error" to 401, "permission_error" to 403, "not_found_error" to 404,
        "request_too_large" to 413, "billing_error" to 402,
    )
    private val namedTypes = mapOf(
        "provider_unavailable" to 502, "server_error" to 500, "internal_error" to 500, "service_unavailable" to 503,
        "rate_limit_exceeded" to 429, "timeout" to 408, "context_length_exceeded" to 400, "invalid_request" to 400,
    )

    /** Status code of an error object, or null. Looks at code / status (numbers or numeric strings), then the error type. */
    fun code(e: JsonElement): Int? {
        val o = e as? JsonObject ?: return null
        val inner = o["error"] as? JsonObject
        for (src in listOfNotNull(o, inner)) {
            for (k in listOf("code", "status", "status_code", "statusCode")) {
                val p = src[k] as? JsonPrimitive ?: continue
                (p.intOrNull ?: p.contentOrNull?.trim()?.toIntOrNull())?.takeIf { it in 100..599 }?.let { return it }
            }
        }
        for (src in listOfNotNull(o, inner)) {
            for (k in listOf("type", "code", "status")) {
                val t = (src[k] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: continue
                (anthropicTypes[t] ?: namedTypes[t])?.let { return it }
            }
        }
        return null
    }

    fun fromStreamError(e: JsonElement): LlmException = LlmException(e.toString().take(1000), code(e))
}
