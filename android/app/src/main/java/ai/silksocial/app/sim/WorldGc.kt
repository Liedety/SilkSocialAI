package ai.silksocial.app.sim

/** Removes ephemeral personas and their posts once they leave the retention window. */
class WorldGc(private val w: World) {
    suspend fun run(now: Long) {
        val retention = w.settings.ephemeralRetentionHours.coerceAtLeast(1) * 3_600_000L
        val db = w.db
        db.posts().dropOldFromFeed(now - retention)
        db.notifications().deleteOlderThan(now - 14 * 24 * 3_600_000L)

        val candidates = db.bots().gcEphemeral(now - retention) + db.bots().gcReferenced(now - 7 * 24 * 3_600_000L)
        if (candidates.isNotEmpty()) {
            val protectedIds = candidates.chunked(400).flatMap { db.posts().botsInUserThreads(it) }.toSet()
            val recentActors = db.notifications().actorIdsSince(now - 7 * 24 * 3_600_000L)
                .flatMap { it.split(',') }.toSet()
            val doomed = candidates.filter { it !in protectedIds && it !in recentActors }
            doomed.chunked(400).forEach { chunk ->
                val bots = db.bots().getMany(chunk)
                w.avatars.deleteLocal(bots.map { it.avatarLocal })
                val postIds = db.posts().idsByBots(chunk)
                postIds.chunked(400).forEach { db.posts().delete(it) }
                db.bots().delete(chunk)
            }
        }
        var guard = 0
        while (db.posts().deleteOrphans() > 0 && guard < 8) guard++
        db.polls().deleteOrphans()
        db.actions().deleteOrphans()
        db.promotions().deleteOrphans()
        db.botFollowers().deleteOrphans()
    }
}
