package ai.silksocial.app.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
internal val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

internal data class HttpResp(val code: Int, val body: String, val retryAfterMs: Long = 0L)

internal fun parseRetryAfterMs(header: String?): Long {
    val raw = header?.trim() ?: return 0L
    if (raw.isEmpty()) return 0L
    val seconds = raw.toDoubleOrNull()
    if (seconds != null && seconds > 0) {
        return (seconds * 1000.0).toLong().coerceIn(1_000L, 60_000L)
    }
    return 0L
}

/** Executes an OkHttp call, cancelling it when the coroutine is cancelled, preserving Retry-After. */
internal suspend fun OkHttpClient.awaitResp(request: Request): HttpResp =
    suspendCancellableCoroutine { cont ->
        val call = newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val resp = response.use { r ->
                    val retryAfter = parseRetryAfterMs(r.header("Retry-After"))
                    HttpResp(r.code, r.body?.string() ?: "", retryAfter)
                }
                if (cont.isActive) cont.resume(resp)
            }
        })
    }

/** Executes an OkHttp call, cancelling it when the coroutine is cancelled. */
internal suspend fun OkHttpClient.await(request: Request): Pair<Int, String> {
    val r = awaitResp(request)
    return r.code to r.body
}

internal fun errorMessage(code: Int, body: String): String {
    val parsed = runCatching { lenientJson.parseToJsonElement(body).jsonObject }.getOrNull()
    val err = parsed?.get("error")
    val msg = when {
        err is JsonObject -> err["message"]?.jsonPrimitive?.contentOrNull
        err is JsonPrimitive -> err.contentOrNull
        else -> parsed?.get("message")?.jsonPrimitive?.contentOrNull ?: parsed?.get("detail")?.toString()
    }
    return "HTTP $code: ${(msg ?: body).take(300)}"
}

internal fun JsonElement?.intOrZero(): Int = (this as? JsonPrimitive)?.intOrNull ?: 0

/**
 * Client for every OpenAI compatible endpoint: OpenAI, OpenRouter, DeepSeek, Groq, Mistral,
 * xAI, Together, custom servers and SilkSocial Hub.
 */
class OpenAiCompatClient(
    private val http: OkHttpClient,
    baseUrl: String,
    private val apiKey: String,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val jsonMode: Boolean = false,
) : LlmClient {
    private val base = baseUrl.trimEnd('/')

    private fun Request.Builder.auth(): Request.Builder {
        if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey")
        extraHeaders.forEach { (k, v) -> header(k, v) }
        return this
    }

    override suspend fun chat(request: ChatRequest): ChatResult = withContext(Dispatchers.IO) {
        val modelId = ModelCatalogParser.sanitizeChatModel(request.model)
        val reasoning = ModelCatalogParser.isReasoning(modelId)
        val useJsonMode = request.json && jsonMode && !reasoning
        val maxTokens = if (reasoning) maxOf(request.maxTokens * 3, 8192).coerceAtMost(16384) else request.maxTokens.coerceAtMost(8192)
        val messages = request.messages.joinToString(",", "[", "]") { m ->
            val content = if (m.images.isEmpty()) {
                JsonPrimitive(m.text).toString()
            } else {
                val parts = buildList {
                    add("""{"type":"text","text":${JsonPrimitive(m.text)}}""")
                    m.images.forEach { add("""{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,$it"}}""") }
                }
                parts.joinToString(",", "[", "]")
            }
            """{"role":${JsonPrimitive(m.role)},"content":$content}"""
        }

        fun buildBody(withJsonFormat: Boolean, limit: Int) = buildString {
            append("{\"model\":").append(JsonPrimitive(modelId))
            append(",\"messages\":").append(messages)
            if (!reasoning) append(",\"temperature\":").append(request.temperature)
            append(",\"max_tokens\":").append(limit)
            append(",\"stream\":false")
            if (withJsonFormat) append(",\"response_format\":{\"type\":\"json_object\"}")
            append("}")
        }

        suspend fun send(withJsonFormat: Boolean, limit: Int): HttpResp = http.awaitResp(
            Request.Builder().url("$base/chat/completions").auth()
                .post(buildBody(withJsonFormat, limit).toRequestBody(JSON_MEDIA)).build()
        )

        var resp = send(useJsonMode, maxTokens)
        // Some models/endpoints reject response_format=json_object with 400/404/422; retry cleanly without it.
        if (useJsonMode && resp.code in listOf(400, 404, 422)) {
            resp = send(false, maxTokens)
        }
        val code = resp.code
        val text = resp.body
        if (code !in 200..299) {
            val detail = errorMessage(code, text)
            throw LlmException(code, if (code == 404) "$detail (model=$modelId)" else detail, resp.retryAfterMs)
        }
        var root = runCatching { lenientJson.parseToJsonElement(text).jsonObject }
            .getOrElse { throw LlmException(code, "Invalid response: ${text.take(200)}") }
        var choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: throw LlmException(code, errorMessage(code, text))
        var finishReason = choice["finish_reason"]?.let { (it as? JsonPrimitive)?.contentOrNull } ?: ""
        var message = choice["message"]?.jsonObject
        var content = message?.get("content")?.let { (it as? JsonPrimitive)?.contentOrNull } ?: ""
        var thought = message?.get("reasoning_content")?.let { (it as? JsonPrimitive)?.contentOrNull }
            ?: message?.get("reasoning")?.let { (it as? JsonPrimitive)?.contentOrNull }
            ?: ""

        // Hidden reasoning models (e.g. Qwen3, DeepSeek thinking variants, Gemma 4) can burn a small max_tokens
        // budget inside reasoning_content and leave content blank; auto-retry once with a larger budget.
        if (content.isBlank() && thought.isNotBlank() && maxTokens < 8192) {
            val retry = send(false, 8192)
            if (retry.code in 200..299) {
                val rRoot = runCatching { lenientJson.parseToJsonElement(retry.body).jsonObject }.getOrNull()
                val rChoice = rRoot?.get("choices")?.jsonArray?.firstOrNull()?.jsonObject
                val rMsg = rChoice?.get("message")?.jsonObject
                if (rRoot != null && rChoice != null && rMsg != null) {
                    root = rRoot
                    choice = rChoice
                    finishReason = rChoice["finish_reason"]?.let { (it as? JsonPrimitive)?.contentOrNull } ?: ""
                    message = rMsg
                    content = rMsg["content"]?.let { (it as? JsonPrimitive)?.contentOrNull } ?: ""
                    thought = rMsg["reasoning_content"]?.let { (it as? JsonPrimitive)?.contentOrNull }
                        ?: rMsg["reasoning"]?.let { (it as? JsonPrimitive)?.contentOrNull }
                        ?: ""
                }
            }
        }
        if (content.isBlank() && thought.isNotBlank() && !thought.contains('{')) {
            throw LlmException(
                422,
                "Reasoning model returned empty content (finish_reason=$finishReason).",
            )
        }
        val usage = root["usage"] as? JsonObject
        ChatResult(
            text = content.ifBlank { thought },
            promptTokens = usage?.get("prompt_tokens").intOrZero(),
            completionTokens = usage?.get("completion_tokens").intOrZero(),
        )
    }

    override suspend fun chatStream(request: ChatRequest, onDelta: suspend (String) -> Unit): ChatResult = withContext(Dispatchers.IO) {
        val modelId = ModelCatalogParser.sanitizeChatModel(request.model)
        val reasoning = ModelCatalogParser.isReasoning(modelId)
        val useJsonMode = request.json && jsonMode && !reasoning
        val maxTokens = if (reasoning) maxOf(request.maxTokens * 3, 8192).coerceAtMost(16384) else request.maxTokens.coerceAtMost(8192)
        val messages = request.messages.joinToString(",", "[", "]") { m ->
            val content = if (m.images.isEmpty()) {
                JsonPrimitive(m.text).toString()
            } else {
                val parts = buildList {
                    add("""{"type":"text","text":${JsonPrimitive(m.text)}}""")
                    m.images.forEach { add("""{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,$it"}}""") }
                }
                parts.joinToString(",", "[", "]")
            }
            """{"role":${JsonPrimitive(m.role)},"content":$content}"""
        }

        fun buildStreamBody(withJsonFormat: Boolean) = buildString {
            append("{\"model\":").append(JsonPrimitive(modelId))
            append(",\"messages\":").append(messages)
            if (!reasoning) append(",\"temperature\":").append(request.temperature)
            append(",\"max_tokens\":").append(maxTokens)
            append(",\"stream\":true")
            if (withJsonFormat) append(",\"response_format\":{\"type\":\"json_object\"}")
            append("}")
        }

        val job = kotlin.coroutines.coroutineContext[Job]
        fun openStream(withJsonFormat: Boolean): Response {
            val req = Request.Builder().url("$base/chat/completions").auth()
                .header("Accept", "text/event-stream")
                .post(buildStreamBody(withJsonFormat).toRequestBody(JSON_MEDIA))
                .build()
            val call = http.newCall(req)
            job?.invokeOnCompletion { if (it != null) call.cancel() }
            return call.execute()
        }

        var response = openStream(useJsonMode)
        if (useJsonMode && response.code in listOf(400, 404, 422)) {
            response.close()
            response = openStream(false)
        }

        response.use { resp ->
            val retryAfter = parseRetryAfterMs(resp.header("Retry-After"))
            if (resp.code !in 200..299) {
                val errBody = resp.body?.string() ?: ""
                val detail = errorMessage(resp.code, errBody)
                throw LlmException(resp.code, if (resp.code == 404) "$detail (model=$modelId)" else detail, retryAfter)
            }
            val ct = resp.header("Content-Type")?.lowercase() ?: ""
            // Some endpoints ignore stream=true and return a single JSON response.
            if (ct.contains("application/json")) {
                val raw = resp.body?.string() ?: ""
                val root = runCatching { lenientJson.parseToJsonElement(raw).jsonObject }.getOrNull()
                if (root?.get("error") != null) {
                    val errCode = (root["error"] as? JsonObject)?.get("code").intOrZero().takeIf { it > 0 } ?: 500
                    throw LlmException(errCode, errorMessage(errCode, raw), retryAfter)
                }
                val msg = root?.get("choices")?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
                val text = msg?.get("content")?.let { (it as? JsonPrimitive)?.contentOrNull } ?: ""
                val usage = root?.get("usage") as? JsonObject
                if (text.isNotEmpty()) onDelta(text)
                return@withContext ChatResult(text, usage?.get("prompt_tokens").intOrZero(), usage?.get("completion_tokens").intOrZero())
            }

            val source = resp.body?.source() ?: return@withContext ChatResult("")
            val contentBuf = StringBuilder()
            val thoughtBuf = StringBuilder()
            var promptTok = 0
            var compTok = 0
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (line.isBlank() || line.startsWith(":")) continue
                val payload = if (line.startsWith("data:")) line.removePrefix("data:").trim() else continue
                if (payload == "[DONE]") break
                val chunk = runCatching { lenientJson.parseToJsonElement(payload).jsonObject }.getOrNull() ?: continue
                // OpenRouter and other gateways often deliver provider errors (including 429) inside HTTP 200 SSE chunks.
                val errEl = chunk["error"]
                if (errEl != null) {
                    val errCode = (errEl as? JsonObject)?.get("code").intOrZero().takeIf { it in 400..599 } ?: 502
                    throw LlmException(errCode, errorMessage(errCode, payload), retryAfter)
                }
                (chunk["usage"] as? JsonObject)?.let { u ->
                    val pt = u["prompt_tokens"].intOrZero()
                    val ctOut = u["completion_tokens"].intOrZero()
                    if (pt > 0) promptTok = pt
                    if (ctOut > 0) compTok = ctOut
                }
                val choice = chunk["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: continue
                val delta = choice["delta"]?.jsonObject ?: continue
                val piece = delta["content"]?.let { (it as? JsonPrimitive)?.contentOrNull }
                if (!piece.isNullOrEmpty()) {
                    contentBuf.append(piece)
                    onDelta(piece)
                }
                val rPiece = delta["reasoning_content"]?.let { (it as? JsonPrimitive)?.contentOrNull }
                    ?: delta["reasoning"]?.let { (it as? JsonPrimitive)?.contentOrNull }
                if (!rPiece.isNullOrEmpty()) thoughtBuf.append(rPiece)
            }
            val finalContent = contentBuf.toString()
            val finalThought = thoughtBuf.toString()
            if (finalContent.isBlank() && finalThought.isNotBlank() && !finalThought.contains('{')) {
                // Hidden reasoning model exhausted budget during stream -> fallback to non-streaming large-budget chat.
                val fallback = chat(request.copy(maxTokens = maxOf(request.maxTokens, 8192), disableReasoning = false))
                if (fallback.text.isNotEmpty()) onDelta(fallback.text)
                return@withContext fallback
            }
            ChatResult(finalContent.ifBlank { finalThought }, promptTok, compTok)
        }
    }

    override suspend fun listModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$base/models").auth().get().build()
        val (code, text) = http.await(req)
        if (code !in 200..299) throw LlmException(code, errorMessage(code, text))
        ModelCatalogParser.parseOpenAiModels(text)
    }
}

class AnthropicClient(private val http: OkHttpClient, private val apiKey: String) : LlmClient {
    private val base = "https://api.anthropic.com/v1"

    private fun Request.Builder.auth() = header("x-api-key", apiKey).header("anthropic-version", "2023-06-01")

    override suspend fun chat(request: ChatRequest): ChatResult = withContext(Dispatchers.IO) {
        val system = request.messages.filter { it.role == "system" }.joinToString("\n\n") { it.text }
        val messages = request.messages.filter { it.role != "system" }.joinToString(",", "[", "]") { m ->
            val parts = buildList {
                m.images.forEach {
                    add("""{"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"$it"}}""")
                }
                add("""{"type":"text","text":${JsonPrimitive(m.text)}}""")
            }
            """{"role":${JsonPrimitive(if (m.role == "assistant") "assistant" else "user")},"content":${parts.joinToString(",", "[", "]")}}"""
        }
        val body = buildString {
            append("{\"model\":").append(JsonPrimitive(request.model))
            append(",\"max_tokens\":").append(request.maxTokens)
            append(",\"temperature\":").append(request.temperature.coerceIn(0f, 1f))
            if (system.isNotBlank()) append(",\"system\":").append(JsonPrimitive(system))
            append(",\"messages\":").append(messages)
            append("}")
        }
        val req = Request.Builder().url("$base/messages").auth().post(body.toRequestBody(JSON_MEDIA)).build()
        val resp = http.awaitResp(req)
        if (resp.code !in 200..299) throw LlmException(resp.code, errorMessage(resp.code, resp.body), resp.retryAfterMs)
        val root = lenientJson.parseToJsonElement(resp.body).jsonObject
        val content = root["content"]?.jsonArray?.mapNotNull { part ->
            val o = part.jsonObject
            if (o["type"]?.jsonPrimitive?.contentOrNull == "text") o["text"]?.jsonPrimitive?.contentOrNull else null
        }?.joinToString("") ?: ""
        val usage = root["usage"] as? JsonObject
        ChatResult(content, usage?.get("input_tokens").intOrZero(), usage?.get("output_tokens").intOrZero())
    }

    override suspend fun listModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$base/models?limit=100").auth().get().build()
        val (code, text) = http.await(req)
        if (code !in 200..299) throw LlmException(code, errorMessage(code, text))
        val root = lenientJson.parseToJsonElement(text).jsonObject
        root["data"]?.jsonArray?.map { el ->
            val o = el.jsonObject
            val id = o["id"]?.jsonPrimitive?.contentOrNull ?: ""
            ModelInfo(id, o["display_name"]?.jsonPrimitive?.contentOrNull ?: id, vision = true)
        }?.filter { it.id.isNotBlank() } ?: emptyList()
    }
}

class GeminiClient(private val http: OkHttpClient, private val apiKey: String) : LlmClient {
    private val base = "https://generativelanguage.googleapis.com/v1beta"

    override suspend fun chat(request: ChatRequest): ChatResult = withContext(Dispatchers.IO) {
        val model = request.model.removePrefix("models/")
        val isGemma = model.contains("gemma", ignoreCase = true)
        val system = request.messages.filter { it.role == "system" }.joinToString("\n\n") { it.text }
        val nonSystem = request.messages.filter { it.role != "system" }

        fun buildBody(useSystemField: Boolean, useJsonMime: Boolean): String {
            val effectiveMsgs = if (!useSystemField && system.isNotBlank()) {
                val firstUser = nonSystem.indexOfFirst { it.role != "assistant" }
                if (firstUser >= 0) {
                    nonSystem.mapIndexed { idx, m ->
                        if (idx == firstUser) m.copy(text = "$system\n\n${m.text}") else m
                    }
                } else {
                    listOf(ChatMessage("user", system)) + nonSystem
                }
            } else {
                nonSystem
            }
            val contents = effectiveMsgs.joinToString(",", "[", "]") { m ->
                val parts = buildList {
                    add("""{"text":${JsonPrimitive(m.text)}}""")
                    m.images.forEach { add("""{"inline_data":{"mime_type":"image/jpeg","data":"$it"}}""") }
                }
                """{"role":"${if (m.role == "assistant") "model" else "user"}","parts":${parts.joinToString(",", "[", "]")}}"""
            }
            // The app itself applies no content filter; provider side thresholds are set to the minimum.
            val safety = listOf(
                "HARM_CATEGORY_HARASSMENT", "HARM_CATEGORY_HATE_SPEECH",
                "HARM_CATEGORY_SEXUALLY_EXPLICIT", "HARM_CATEGORY_DANGEROUS_CONTENT", "HARM_CATEGORY_CIVIC_INTEGRITY",
            ).joinToString(",", "[", "]") { """{"category":"$it","threshold":"BLOCK_NONE"}""" }
            return buildString {
                append("{\"contents\":").append(contents)
                if (useSystemField && system.isNotBlank()) {
                    append(",\"systemInstruction\":{\"parts\":[{\"text\":").append(JsonPrimitive(system)).append("}]}")
                }
                append(",\"safetySettings\":").append(safety)
                append(",\"generationConfig\":{\"temperature\":").append(request.temperature)
                append(",\"maxOutputTokens\":").append(request.maxTokens)
                if (useJsonMime) append(",\"responseMimeType\":\"application/json\"")
                append("}}")
            }
        }

        suspend fun send(useSystemField: Boolean, useJsonMime: Boolean): HttpResp = http.awaitResp(
            Request.Builder().url("$base/models/$model:generateContent?key=$apiKey")
                .post(buildBody(useSystemField, useJsonMime).toRequestBody(JSON_MEDIA)).build()
        )

        var resp = send(useSystemField = !isGemma, useJsonMime = request.json && !isGemma)
        if (!isGemma && resp.code == 400) {
            resp = send(useSystemField = false, useJsonMime = false)
        }
        if (resp.code !in 200..299) throw LlmException(resp.code, errorMessage(resp.code, resp.body), resp.retryAfterMs)
        val root = lenientJson.parseToJsonElement(resp.body).jsonObject
        val candidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
        val parts = candidate?.get("content")?.jsonObject?.get("parts")?.jsonArray
        val content = parts?.mapNotNull { p ->
            val o = p.jsonObject
            if (o["thought"]?.jsonPrimitive?.contentOrNull == "true") null else o["text"]?.jsonPrimitive?.contentOrNull
        }?.joinToString("") ?: ""
        if (content.isBlank()) {
            val reason = candidate?.get("finishReason")?.jsonPrimitive?.contentOrNull
                ?: root["promptFeedback"]?.jsonObject?.get("blockReason")?.jsonPrimitive?.contentOrNull
            throw LlmException(422, "Empty response from provider: ${reason ?: "unknown"}")
        }
        val usage = root["usageMetadata"] as? JsonObject
        ChatResult(content, usage?.get("promptTokenCount").intOrZero(), usage?.get("candidatesTokenCount").intOrZero())
    }

    override suspend fun listModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$base/models?pageSize=200&key=$apiKey").get().build()
        val (code, text) = http.await(req)
        if (code !in 200..299) throw LlmException(code, errorMessage(code, text))
        val root = lenientJson.parseToJsonElement(text).jsonObject
        root["models"]?.jsonArray?.mapNotNull { el ->
            val o = el.jsonObject
            val methods = o["supportedGenerationMethods"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
            if ("generateContent" !in methods) return@mapNotNull null
            val id = (o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null).removePrefix("models/")
            if (ModelCatalogParser.isNonChat(id)) return@mapNotNull null
            ModelInfo(
                id = id,
                name = o["displayName"]?.jsonPrimitive?.contentOrNull ?: id,
                vision = id.contains("gemini") || id.contains("gemma-3") || id.contains("gemma-4"),
                contextLength = o["inputTokenLimit"].intOrZero().takeIf { it > 0 },
            )
        } ?: emptyList()
    }
}
