package ai.silksocial.app.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class ProviderKind { OPENAI, ANTHROPIC, GEMINI }

data class Provider(
    val id: String,
    val name: String,
    val kind: ProviderKind,
    val baseUrl: String,
    val keyHint: String,
    val jsonMode: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val concurrency: Int = 3,
)

object ProviderCatalog {
    const val CUSTOM = "custom"
    const val LOCAL = "local"

    val all: List<Provider> = listOf(
        Provider(
            "openrouter", "OpenRouter", ProviderKind.OPENAI, "https://openrouter.ai/api/v1", "sk-or-...",
            headers = mapOf("HTTP-Referer" to "https://silksocial.app", "X-Title" to "SilkSocialAI"),
        ),
        Provider("openai", "OpenAI", ProviderKind.OPENAI, "https://api.openai.com/v1", "sk-...", jsonMode = true),
        Provider("anthropic", "Anthropic", ProviderKind.ANTHROPIC, "https://api.anthropic.com/v1", "sk-ant-..."),
        Provider("gemini", "Google Gemini", ProviderKind.GEMINI, "https://generativelanguage.googleapis.com", "AIza..."),
        Provider("deepseek", "DeepSeek", ProviderKind.OPENAI, "https://api.deepseek.com/v1", "sk-...", jsonMode = true),
        Provider("groq", "Groq", ProviderKind.OPENAI, "https://api.groq.com/openai/v1", "gsk_...", jsonMode = true),
        Provider("mistral", "Mistral", ProviderKind.OPENAI, "https://api.mistral.ai/v1", "...", jsonMode = true),
        Provider("xai", "xAI", ProviderKind.OPENAI, "https://api.x.ai/v1", "xai-..."),
        Provider("together", "Together AI", ProviderKind.OPENAI, "https://api.together.xyz/v1", "..."),
        Provider(CUSTOM, "OpenAI-compatible", ProviderKind.OPENAI, "", "..."),
    )

    fun byId(id: String): Provider = all.firstOrNull { it.id == id } ?: all.first()

    fun local(url: String): Provider =
        Provider(LOCAL, "SilkSocial Hub", ProviderKind.OPENAI, normalizeLocalUrl(url), "", jsonMode = false, concurrency = 1)

    /** Normalizes a custom OpenAI-compatible base URL entered by the user. */
    fun normalizeCloudBaseUrl(raw: String): String {
        var url = raw.trim()
        if (url.isBlank()) return ""
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) url = "https://$url"
        url = url.trimEnd('/')
        for (suffix in listOf("/chat/completions", "/completions", "/models")) {
            if (url.endsWith(suffix, ignoreCase = true)) {
                url = url.dropLast(suffix.length).trimEnd('/')
            }
        }
        return url
    }

    /** Accepts "192.168.1.5", "192.168.1.5:8095", "http://.../v1" and silksocial://pair?url=... payloads. */
    fun normalizeLocalUrl(raw: String): String {
        var url = raw.trim()
        if (url.startsWith("silksocial://", ignoreCase = true)) {
            val q = url.substringAfter("url=", "")
            url = java.net.URLDecoder.decode(q.substringBefore('&'), "UTF-8")
        }
        if (url.isBlank()) return ""
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) url = "http://$url"
        url = url.trimEnd('/')
        val hostPart = url.substringAfter("://").substringBefore('/')
        if (!hostPart.contains(':') && !url.startsWith("https", true)) {
            url = url.replaceFirst(hostPart, "$hostPart:8095")
        }
        if (!url.endsWith("/v1", ignoreCase = true)) url = "$url/v1"
        return url
    }
}

object ModelCatalogParser {
    private val visionHints = listOf(
        "vision", "-vl", "vl-", "_vl", "gpt-4o", "gpt-4.1", "gpt-5", "o3", "o4", "claude-3", "claude-sonnet",
        "claude-opus", "claude-haiku", "gemini", "pixtral", "llava", "qwen-vl", "qwen2-vl", "qwen2.5-vl",
        "qwen3-vl", "grok-2-vision", "grok-4", "llama-4", "gemma-3", "gemma-4", "internvl", "minicpm-v",
        "molmo", "multimodal", "omni", "mistral-medium", "mistral-small-3",
    )
    private val nonChatHints = listOf(
        ":batch", "-batch", "embed", "whisper", "tts", "dall-e", "moderation", "audio", "transcribe", "rerank",
        "stable-diffusion", "flux", "sdxl", "imagen", "veo", "aqa", "text-search", "babbage", "davinci-002",
    )

    private val reasoningHints = listOf(
        "reasoner", "-r1", "/r1", "r1-", ":r1", "thinking", "qwq", "o1-", "o1:", "/o1", "o3-", "o3:", "/o3", "o4-", "/o4",
    )

    fun isNonChat(id: String): Boolean = nonChatHints.any { id.lowercase().contains(it) }

    /** Strips unsupported offline suffixes (e.g. OpenRouter ':batch') so chat/completions stays valid. */
    fun sanitizeChatModel(id: String): String {
        val trimmed = id.trim()
        return if (trimmed.endsWith(":batch", ignoreCase = true)) {
            trimmed.dropLast(":batch".length)
        } else {
            trimmed
        }
    }

    fun isFreeModel(id: String): Boolean = id.trim().endsWith(":free", ignoreCase = true)

    fun isReasoning(id: String): Boolean {
        val l = id.lowercase()
        return l == "o1" || l == "o3" || l == "o4" || reasoningHints.any { l.contains(it) }
    }

    fun guessVision(id: String): Boolean = visionHints.any { id.lowercase().contains(it) }

    /** Parses OpenAI-style /models, including OpenRouter modality metadata. */
    fun parseOpenAiModels(body: String): List<ModelInfo> {
        val root = runCatching { lenientJson.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["data"] ?: root["models"])?.jsonArray ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.contentOrNull ?: o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (isNonChat(id)) return@mapNotNull null
            val arch = o["architecture"] as? JsonObject
            val outModalities = arch?.get("output_modalities")?.let { m ->
                runCatching { m.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase() } }.getOrNull()
            }
            if (outModalities != null && outModalities.isNotEmpty() && "text" !in outModalities) return@mapNotNull null
            val modalities = arch?.get("input_modalities")?.let { m ->
                runCatching { m.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrNull()
            }
            val explicitVision = when {
                modalities != null -> "image" in modalities
                o["vision"] != null -> o["vision"]?.jsonPrimitive?.contentOrNull == "true"
                else -> null
            }
            ModelInfo(
                id = id,
                name = o["name"]?.jsonPrimitive?.contentOrNull ?: id,
                vision = explicitVision,
                contextLength = o["context_length"].intOrZero().takeIf { it > 0 },
            )
        }.sortedBy { it.id.lowercase() }
    }

    fun isVision(model: ModelInfo): Boolean = model.vision ?: guessVision(model.id)
}
