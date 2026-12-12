package com.pocketagent.app.llm

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class ProviderType(val label: String, val defaultBaseUrl: String, val defaultModel: String, val keyUrl: String) {
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", "https://platform.openai.com/api-keys"),
    ANTHROPIC("Anthropic", "https://api.anthropic.com/v1", "claude-sonnet-4-5", "https://console.anthropic.com/settings/keys"),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash", "https://aistudio.google.com/apikey"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini", "https://openrouter.ai/keys"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat", "https://platform.deepseek.com/api_keys"),
    GROQ("Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile", "https://console.groq.com/keys"),
    CUSTOM("Custom (OpenAI-compatible)", "http://192.168.1.10:11434/v1", "llama3.1", "");
}

@Serializable
data class ProviderConfig(
    val id: String,
    val type: ProviderType,
    val name: String,
    val baseUrl: String,
    val apiKey: String = "",
    val model: String,
    val models: List<String> = emptyList(),
)

@Serializable
data class ToolCall(
    val id: String, val name: String, val arguments: String,
    /** v1.3: the turn's reasoning to send back with this call (Anthropic thinking blocks as JSON, DeepSeek reasoning_content); first call of a turn only. */
    val thinking: String? = null,
)

/** An image attached to a user message (base64, no data: prefix). */
data class ImagePart(val mime: String, val base64: String)

data class LlmMessage(
    val role: String,                 // user | assistant | tool
    val content: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val images: List<ImagePart> = emptyList(),
    /** v1.3.4 (LLM-02): a tool result that is an error (Anthropic tool_result is_error). */
    val isError: Boolean = false,
)

data class ToolSpec(val name: String, val description: String, val parameters: JsonObject)

data class LlmRequest(
    val model: String,
    val system: String,
    val messages: List<LlmMessage>,
    val tools: List<ToolSpec> = emptyList(),
    val maxTokens: Int = 8192,
    /** v1.3: effort for this call (null = send nothing; the client maps it per provider, see EffortMap). */
    val effort: Effort? = null,
)

data class LlmResult(
    val text: String,
    val toolCalls: List<ToolCall>,
    val inputTokens: Long,
    val outputTokens: Long,
    val stopReason: String?,
    /** v1.3: reasoning / thinking tokens when the API reports them (already included in [outputTokens]). */
    val reasoningTokens: Long = 0,
)

class LlmException(message: String, val code: Int? = null, val retryAfterSec: Long? = null) : Exception(message)

interface LlmClient {
    /** Streams a completion; [onDelta] receives text chunks as they arrive. */
    suspend fun complete(req: LlmRequest, onDelta: (String) -> Unit): LlmResult
    suspend fun listModels(): List<String>
    /** Embeddings (OpenAI-compatible /embeddings). Throws if the provider has none. */
    suspend fun embed(model: String, inputs: List<String>): List<FloatArray> = throw LlmException("Embeddings not supported by this provider")
}

object LlmClients {
    fun forProvider(p: ProviderConfig): LlmClient = when (p.type) {
        ProviderType.ANTHROPIC -> AnthropicClient(p)
        else -> OpenAiCompatClient(p)
    }
}
