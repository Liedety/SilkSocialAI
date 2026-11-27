package ai.silksocial.app.ai

import ai.silksocial.app.data.settings.AiMode
import ai.silksocial.app.data.settings.AiPurpose
import ai.silksocial.app.data.settings.AppSettings
import ai.silksocial.app.data.settings.SecureKeyStore
import ai.silksocial.app.data.settings.SettingsRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class RateLimitedException(val retryInMs: Long) : Exception("Request limit per hour reached")
class AiNotConfiguredException : Exception("AI is not configured")

/** Sliding one hour window limiter. */
class RateLimiter(private val clock: () -> Long = System::currentTimeMillis) {
    private val stamps = ArrayDeque<Long>()

    @Synchronized
    fun tryAcquire(limitPerHour: Int): Long {
        val now = clock()
        while (stamps.isNotEmpty() && now - stamps.first() > HOUR) stamps.removeFirst()
        if (limitPerHour > 0 && stamps.size >= limitPerHour) return HOUR - (now - stamps.first()) + 1000
        stamps.addLast(now)
        return 0
    }

    @Synchronized
    fun used(): Int {
        val now = clock()
        return stamps.count { now - it <= HOUR }
    }

    companion object {
        const val HOUR = 3_600_000L
    }
}

data class AiStatus(val busy: Int = 0, val lastError: String? = null, val lastErrorAt: Long = 0)

/** Routes text and vision requests to the configured provider and accounts usage. */
class AiGateway(
    private val settings: SettingsRepository,
    private val keys: SecureKeyStore,
) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(360, TimeUnit.SECONDS)
        .build()

    private val limiter = RateLimiter()
    private var semaphore = Semaphore(3)
    private var semaphoreSize = 3
    /** The local PC server runs one generation at a time; it gets its own queue so cloud calls never wait on it. */
    private val localSemaphore = Semaphore(1)
    @Volatile private var rateLimitUntil: Long = 0L
    @Volatile private var lastRequestFinishedAt: Long = 0L
    @Volatile private var adaptiveFreeGapMs: Long = 1_500L
    @Volatile private var cleanStreak: Int = 0

    private val _status = MutableStateFlow(AiStatus())
    val status: StateFlow<AiStatus> = _status

    fun resetCooldown() {
        rateLimitUntil = 0L
        lastRequestFinishedAt = 0L
        adaptiveFreeGapMs = 1_500L
        cleanStreak = 0
    }

    /** True when the cloud provider has a chat model (and a key, unless it is a keyless custom endpoint). */
    fun cloudReady(s: AppSettings = settings.current): Boolean =
        s.textModel.isNotBlank() && (s.providerId == ProviderCatalog.CUSTOM || keys.get(s.providerId).isNotBlank())

    fun localReady(s: AppSettings = settings.current): Boolean = s.localUrl.isNotBlank()

    /** Backend that serves [purpose]: the per-purpose route when that backend is ready, else the primary mode. */
    fun modeFor(s: AppSettings, purpose: AiPurpose): AiMode {
        val route = s.aiRoutes[purpose.key]
        if (route == AiMode.CLOUD && cloudReady(s) && (purpose != AiPurpose.VISION || s.visionModel.isNotBlank())) return AiMode.CLOUD
        if (route == AiMode.LOCAL && localReady(s) && (purpose != AiPurpose.VISION || s.localVision)) return AiMode.LOCAL
        return s.aiMode
    }

    fun isConfigured(s: AppSettings = settings.current): Boolean = when (s.aiMode) {
        AiMode.CLOUD -> s.textModel.isNotBlank()
        AiMode.LOCAL -> s.localUrl.isNotBlank()
        AiMode.NONE -> false
    }

    private fun isConfigured(s: AppSettings, mode: AiMode): Boolean = when (mode) {
        AiMode.CLOUD -> s.textModel.isNotBlank()
        AiMode.LOCAL -> s.localUrl.isNotBlank()
        AiMode.NONE -> false
    }

    fun visionAvailable(s: AppSettings = settings.current): Boolean = when (modeFor(s, AiPurpose.VISION)) {
        AiMode.CLOUD -> s.visionModel.isNotBlank()
        AiMode.LOCAL -> s.localVision
        AiMode.NONE -> false
    }

    /** Free / rate limited cloud models (only relevant when [purpose] actually goes to the cloud). */
    fun isRateSensitive(s: AppSettings = settings.current, model: String = s.textModel, purpose: AiPurpose = AiPurpose.FEED): Boolean =
        modeFor(s, purpose) == AiMode.CLOUD && (
            ModelCatalogParser.isFreeModel(model) ||
                (s.providerId == "gemini" && model.contains("gemma", ignoreCase = true))
            )

    fun concurrency(s: AppSettings = settings.current): Int = when {
        s.aiMode == AiMode.LOCAL -> 1
        isRateSensitive(s) -> 1
        else -> ProviderCatalog.byId(s.providerId).concurrency
    }

    private fun cloudConcurrency(s: AppSettings): Int = when {
        ModelCatalogParser.isFreeModel(s.textModel) || (s.providerId == "gemini" && s.textModel.contains("gemma", true)) -> 1
        else -> ProviderCatalog.byId(s.providerId).concurrency
    }

    /** Builds a client for an explicit provider, used by onboarding before settings are saved. */
    fun clientFor(provider: Provider, apiKey: String, customBaseUrl: String = ""): LlmClient = when (provider.kind) {
        ProviderKind.ANTHROPIC -> AnthropicClient(http, apiKey)
        ProviderKind.GEMINI -> GeminiClient(http, apiKey)
        ProviderKind.OPENAI -> OpenAiCompatClient(
            http,
            if (provider.id == ProviderCatalog.CUSTOM) ProviderCatalog.normalizeCloudBaseUrl(customBaseUrl) else provider.baseUrl,
            apiKey,
            provider.headers,
            provider.jsonMode,
        )
    }

    private fun client(s: AppSettings, mode: AiMode): LlmClient = when (mode) {
        // json_object lets SilkSocial Hub end generation right after the JSON (no invented "USER:" turns).
        AiMode.LOCAL -> OpenAiCompatClient(http, ProviderCatalog.normalizeLocalUrl(s.localUrl), "", jsonMode = true)
        AiMode.CLOUD -> clientFor(ProviderCatalog.byId(s.providerId), keys.get(s.providerId), s.customBaseUrl)
        AiMode.NONE -> throw AiNotConfiguredException()
    }

    private fun textModel(s: AppSettings, mode: AiMode) =
        if (mode == AiMode.LOCAL) s.localModelName.ifBlank { "local" } else ModelCatalogParser.sanitizeChatModel(s.textModel)
    private fun visionModel(s: AppSettings, mode: AiMode) =
        if (mode == AiMode.LOCAL) s.localModelName.ifBlank { "local" } else ModelCatalogParser.sanitizeChatModel(s.visionModel)

    @Synchronized
    private fun currentSemaphore(s: AppSettings, mode: AiMode): Semaphore {
        if (mode == AiMode.LOCAL) return localSemaphore
        val size = cloudConcurrency(s)
        if (size != semaphoreSize) {
            semaphore = Semaphore(size)
            semaphoreSize = size
        }
        return semaphore
    }

    suspend fun text(
        system: String,
        user: String,
        json: Boolean = true,
        maxTokens: Int = 3000,
        temperature: Float? = null,
        purpose: AiPurpose = AiPurpose.FEED,
    ): String {
        val s = settings.current
        val mode = modeFor(s, purpose)
        if (!isConfigured(s, mode)) throw AiNotConfiguredException()
        return run(s, mode, ChatRequest(
            model = textModel(s, mode),
            messages = listOf(ChatMessage("system", system), ChatMessage("user", user)),
            json = json,
            temperature = temperature ?: s.temperature,
            maxTokens = maxTokens,
            disableReasoning = s.fastMode,
        ))
    }

    suspend fun textStream(
        system: String,
        user: String,
        json: Boolean = true,
        maxTokens: Int = 3000,
        temperature: Float? = null,
        purpose: AiPurpose = AiPurpose.FEED,
        onDelta: suspend (String) -> Unit,
    ): String {
        val s = settings.current
        val mode = modeFor(s, purpose)
        if (!isConfigured(s, mode)) throw AiNotConfiguredException()
        return run(
            s,
            mode,
            ChatRequest(
                model = textModel(s, mode),
                messages = listOf(ChatMessage("system", system), ChatMessage("user", user)),
                json = json,
                temperature = temperature ?: s.temperature,
                maxTokens = maxTokens,
                disableReasoning = s.fastMode,
            ),
            onDelta = onDelta,
        )
    }

    suspend fun vision(system: String, user: String, imageBase64: String, maxTokens: Int = 600): String {
        val s = settings.current
        if (!visionAvailable(s)) throw AiNotConfiguredException()
        val mode = modeFor(s, AiPurpose.VISION)
        return run(s, mode, ChatRequest(
            model = visionModel(s, mode),
            messages = listOf(ChatMessage("system", system), ChatMessage("user", user, listOf(imageBase64))),
            json = false,
            temperature = 0.7f,
            maxTokens = maxTokens,
        ))
    }

    private suspend fun run(s: AppSettings, mode: AiMode, request: ChatRequest, onDelta: (suspend (String) -> Unit)? = null): String {
        val wait = limiter.tryAcquire(s.requestsPerHour)
        if (wait > 0) throw RateLimitedException(wait)
        val sem = currentSemaphore(s, mode)
        val rateSensitive = mode == AiMode.CLOUD && (
            ModelCatalogParser.isFreeModel(request.model) || (s.providerId == "gemini" && request.model.contains("gemma", true))
            )
        val maxRateRetries = 1
        var attempt = 0
        while (true) {
            val cooldownWait = if (mode == AiMode.CLOUD) rateLimitUntil - System.currentTimeMillis() else 0L
            if (cooldownWait > 0) delay(cooldownWait)
            val outcome = sem.withPermit {
                _status.value = _status.value.copy(busy = _status.value.busy + 1)
                try {
                    if (rateSensitive && lastRequestFinishedAt > 0) {
                        val minGap = adaptiveFreeGapMs - (System.currentTimeMillis() - lastRequestFinishedAt)
                        if (minGap > 0) delay(minGap)
                    }
                    val c = client(s, mode)
                    val result = if (onDelta != null && s.fastMode) {
                        c.chatStream(request, onDelta)
                    } else {
                        c.chat(request)
                    }
                    if (mode == AiMode.CLOUD) lastRequestFinishedAt = System.currentTimeMillis()
                    if (rateSensitive) {
                        cleanStreak++
                        if (cleanStreak >= 3 && adaptiveFreeGapMs > 1_500L) {
                            adaptiveFreeGapMs = (adaptiveFreeGapMs - 700L).coerceAtLeast(1_500L)
                            cleanStreak = 0
                        }
                    }
                    account(result, if (mode == AiMode.LOCAL) "local" else s.providerId)
                    _status.value = _status.value.copy(lastError = null)
                    Result.success(result.text)
                } catch (e: Exception) {
                    if (mode == AiMode.CLOUD) lastRequestFinishedAt = System.currentTimeMillis()
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Result.failure(e)
                } finally {
                    _status.value = _status.value.copy(busy = (_status.value.busy - 1).coerceAtLeast(0))
                }
            }
            if (outcome.isSuccess) return outcome.getOrThrow()
            val err = outcome.exceptionOrNull()!!
            if (err is LlmException && err.isRateLimit) {
                cleanStreak = 0
                if (rateSensitive) {
                    adaptiveFreeGapMs = (adaptiveFreeGapMs + 1_500L).coerceAtMost(6_000L)
                }
                if (attempt < maxRateRetries) {
                    val baseWait = 3_500L + Random.nextLong(500L, 1_500L)
                    val waitMs = maxOf(err.retryAfterMs, baseWait).coerceAtMost(12_000L)
                    rateLimitUntil = maxOf(rateLimitUntil, System.currentTimeMillis() + waitMs)
                    attempt++
                    delay(waitMs)
                    continue
                }
                val nextWait = maxOf(err.retryAfterMs, 8_000L).coerceAtMost(15_000L)
                rateLimitUntil = maxOf(rateLimitUntil, System.currentTimeMillis() + nextWait)
                throw LlmException(429, err.message ?: "HTTP 429: Too many requests", nextWait)
            }
            _status.value = _status.value.copy(lastError = err.message ?: err.javaClass.simpleName, lastErrorAt = System.currentTimeMillis())
            throw err
        }
    }

    fun requestsLastHour(): Int = limiter.used()

    private suspend fun account(result: ChatResult, providerKey: String) {
        val prompt = result.promptTokens.toLong().coerceAtLeast(0)
        val completion = result.completionTokens.toLong().coerceAtLeast(0)
        val tokens = prompt + completion
        val today = LocalDate.now().toString()
        settings.update { s ->
            val sameDay = s.usageDay == today
            val prev = s.providerUsage[providerKey] ?: ai.silksocial.app.data.settings.ProviderUsage()
            val updatedProvider = prev.copy(
                requests = prev.requests + 1,
                promptTokens = prev.promptTokens + prompt,
                completionTokens = prev.completionTokens + completion,
            )
            s.copy(
                usageDay = today,
                requestsToday = (if (sameDay) s.requestsToday else 0) + 1,
                tokensToday = (if (sameDay) s.tokensToday else 0) + tokens,
                promptTokensToday = (if (sameDay) s.promptTokensToday else 0) + prompt,
                completionTokensToday = (if (sameDay) s.completionTokensToday else 0) + completion,
                requestsTotal = s.requestsTotal + 1,
                tokensTotal = s.tokensTotal + tokens,
                promptTokensTotal = s.promptTokensTotal + prompt,
                completionTokensTotal = s.completionTokensTotal + completion,
                providerUsage = s.providerUsage + (providerKey to updatedProvider),
            )
        }
    }
}
