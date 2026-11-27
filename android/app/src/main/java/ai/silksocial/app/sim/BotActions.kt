package ai.silksocial.app.sim

import ai.silksocial.app.ai.DmReason
import ai.silksocial.app.data.db.PostEntity
import ai.silksocial.app.data.db.TaskKind
import kotlinx.serialization.json.put

/** Turns what the human asks for (calls to action) into real bot behaviour, scheduled through the task queue. */
class BotActions(private val w: World, private val queue: TaskQueue) {

    /** Queues a grounded first DM from [botId] (or a bot picked at run time when null). */
    suspend fun scheduleOpener(
        profileId: Long,
        botId: String?,
        reason: DmReason,
        context: String,
        delayMs: Long = 0,
        postId: String? = null,
        key: String? = null,
    ): Boolean = queue.enqueue(
        TaskKind.DM_OPENER,
        key ?: "dm_open:$profileId:${botId ?: postId ?: "x"}:${reason.name}",
        priority = 70,
        delayMs = delayMs,
    ) {
        put("pid", profileId.toInt())
        if (botId != null) put("botId", botId)
        if (postId != null) put("postId", postId)
        put("reason", reason.name)
        put("context", context.take(240))
    }

    /**
     * A post that asks people to write in DMs gets a few real message requests over the promotion window
     * (more reach, more messages), from bots that are into the topic or already replied under it.
     */
    suspend fun onUserPostIntents(post: PostEntity, intents: Set<Intent>, likes: Int, durationMs: Long) {
        if (Intent.DM !in intents) return
        val count = when {
            likes >= 200 -> 4
            likes >= 40 -> 3
            likes >= 8 -> 2
            else -> 1
        }
        val window = durationMs.coerceIn(30_000L, 3 * 3_600_000L)
        repeat(count) { i ->
            val delay = 15_000L + (window * ((i + 0.3) / count) * w.rnd.nextDouble(0.6, 1.1)).toLong()
            scheduleOpener(
                post.profileId, null, DmReason.POST_ASKED_DM, post.text,
                delayMs = delay, postId = post.id, key = "dm_open:${post.id}:$i",
            )
        }
    }

    /** Some repliers under a "write me" post also slide into DMs right after replying. */
    suspend fun afterRepliesToUserPost(post: PostEntity, created: List<PostEntity>) {
        if (Intent.DM !in Intents.detect(post.text) || created.isEmpty()) return
        val bot = created.shuffled(w.rnd).firstOrNull { w.rnd.nextFloat() < 0.35f } ?: return
        scheduleOpener(
            post.profileId, bot.authorId, DmReason.POST_ASKED_DM, post.text,
            delayMs = w.rnd.nextLong(10_000, 60_000), postId = post.id,
        )
    }
}
