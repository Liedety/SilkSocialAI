package ai.silksocial.app.ai

data class ChatMessage(
    val role: String,
    val text: String,
    /** Base64 encoded JPEG images (without data: prefix). */
    val images: List<String> = emptyList(),
)

data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val json: Boolean = false,
    val temperature: Float = 1f,
    val maxTokens: Int = 2048,
    val disableReasoning: Boolean = false,
)

data class ChatResult(
    val text: String,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
)

data class ModelInfo(
    val id: String,
    val name: String = id,
    /** True or false when the provider reports modalities, null when unknown. */
    val vision: Boolean? = null,
    val contextLength: Int? = null,
)

class LlmException(val code: Int, message: String, val retryAfterMs: Long = 0L) : Exception(message) {
    val isAuth: Boolean get() = code == 401 || code == 403
    val isRateLimit: Boolean get() = code == 429
}

interface LlmClient {
    suspend fun chat(request: ChatRequest): ChatResult
    suspend fun chatStream(request: ChatRequest, onDelta: suspend (String) -> Unit): ChatResult {
        val r = chat(request)
        if (r.text.isNotEmpty()) onDelta(r.text)
        return r
    }
    suspend fun listModels(): List<ModelInfo>
}
