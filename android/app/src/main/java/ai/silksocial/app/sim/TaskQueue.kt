package ai.silksocial.app.sim

import ai.silksocial.app.data.db.TaskDao
import ai.silksocial.app.data.db.TaskEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import ai.silksocial.app.ai.LlmException
import ai.silksocial.app.ai.RateLimitedException
import ai.silksocial.app.ai.AiNotConfiguredException
import ai.silksocial.app.ai.lenientJson

/** Persistent, deduplicated queue of AI work items that survives restarts. */
class TaskQueue(private val dao: TaskDao) {
    private val signal = Channel<Unit>(Channel.CONFLATED)

    suspend fun enqueue(
        kind: String,
        dedupeKey: String,
        priority: Int = 0,
        delayMs: Long = 0,
        payload: JsonObjectBuilder.() -> Unit = {},
    ): Boolean {
        val id = dao.insert(TaskEntity(
            kind = kind,
            payload = buildJsonObject(payload).toString(),
            priority = priority,
            dedupeKey = dedupeKey,
            scheduledAt = System.currentTimeMillis() + delayMs,
        ))
        if (id > 0) signal.trySend(Unit)
        return id > 0
    }

    suspend fun exists(key: String) = dao.exists(key)

    suspend fun existsPrefix(prefix: String) = dao.existsPrefix(prefix)

    fun wake() { signal.trySend(Unit) }

    suspend fun resetRunning() = dao.resetRunning()

    suspend fun rescheduleAllNow() {
        dao.rescheduleAll(System.currentTimeMillis())
        signal.trySend(Unit)
    }

    suspend fun wakeKey(key: String) {
        if (dao.wakeKey(key, System.currentTimeMillis()) > 0) signal.trySend(Unit)
    }

    /**
     * Executes due tasks with up to [parallel] in flight until [shouldStop] returns true.
     * [onIdle] is invoked between polls (used for ticks).
     */
    suspend fun run(
        parallel: Int,
        handler: suspend (TaskEntity, JsonObject) -> Unit,
        onIdle: suspend () -> Unit,
        shouldStop: () -> Boolean,
        onError: (TaskEntity, Throwable) -> Unit,
    ) = coroutineScope {
        val sem = Semaphore(parallel)
        while (isActive && !shouldStop()) {
            onIdle()
            val due = dao.due(System.currentTimeMillis(), parallel * 2)
            var launched = 0
            for (t in due) {
                if (!sem.tryAcquire()) break
                if (dao.claim(t.id) != 1) { sem.release(); continue }
                launched++
                launch {
                    try {
                        val payload = runCatching { lenientJson.parseToJsonElement(t.payload).jsonObject }.getOrElse { JsonObject(emptyMap()) }
                        handler(t, payload)
                        dao.delete(t.id)
                    } catch (e: CancellationException) {
                        dao.retry(t.id, System.currentTimeMillis(), null)
                        throw e
                    } catch (e: RateLimitedException) {
                        dao.retry(t.id, System.currentTimeMillis() + e.retryInMs, e.message)
                    } catch (e: AiNotConfiguredException) {
                        dao.retry(t.id, System.currentTimeMillis() + 60_000, e.message)
                    } catch (e: LlmException) {
                        onError(t, e)
                        val maxAttempts = if (e.isRateLimit) MAX_RATE_LIMIT_ATTEMPTS else MAX_ATTEMPTS
                        if (t.attempts >= maxAttempts) {
                            dao.delete(t.id)
                        } else {
                            val baseBackoff = if (e.isRateLimit) {
                                maxOf(e.retryAfterMs, 8_000L * (t.attempts + 1)).coerceAtMost(30_000L)
                            } else {
                                (5_000L * (t.attempts + 1)).coerceAtMost(20_000L)
                            }
                            dao.retry(t.id, System.currentTimeMillis() + baseBackoff, e.message?.take(300))
                        }
                    } catch (e: Throwable) {
                        onError(t, e)
                        if (t.attempts >= MAX_ATTEMPTS) {
                            dao.delete(t.id)
                        } else {
                            val backoff = (5_000L * (t.attempts + 1)).coerceAtMost(20_000L)
                            dao.retry(t.id, System.currentTimeMillis() + backoff, e.message?.take(300))
                        }
                    } finally {
                        sem.release()
                        signal.trySend(Unit)
                    }
                }
            }
            withTimeoutOrNull(if (launched > 0) 400L else 4_000L) { signal.receive() }
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 4
        const val MAX_RATE_LIMIT_ATTEMPTS = 8
    }
}
