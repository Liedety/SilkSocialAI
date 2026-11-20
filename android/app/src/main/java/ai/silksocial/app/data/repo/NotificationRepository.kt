package ai.silksocial.app.data.repo

import ai.silksocial.app.data.db.AppDatabase
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.NotificationEntity
import ai.silksocial.app.data.db.PostEntity
import ai.silksocial.app.data.db.UserProfileEntity
import ai.silksocial.app.background.Notifier
import ai.silksocial.app.data.settings.SettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class NotificationItem(
    val entity: NotificationEntity,
    val actors: List<BotEntity>,
    val post: PostEntity?,
    val ref: PostEntity?,
)

class NotificationRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val notifier: Notifier,
) {
    private val mutex = Mutex()

    /**
     * Adds to an aggregated notification (same [groupKey]) or creates a new one.
     * [actorIds] are prepended; the 3 most recent are kept for display.
     */
    suspend fun push(
        profileId: Long,
        kind: String,
        groupKey: String,
        postId: String? = null,
        refPostId: String? = null,
        actorIds: List<String> = emptyList(),
        delta: Int = 1,
    ) {
        if (delta <= 0) return
        mutex.withLock {
            val dao = db.notifications()
            val now = System.currentTimeMillis()
            val existing = dao.byKey(profileId, groupKey)
            if (existing == null) {
                dao.insert(NotificationEntity(
                    profileId = profileId, kind = kind, groupKey = groupKey, postId = postId, refPostId = refPostId,
                    actorIds = actorIds.distinct().take(3).joinToString(","), count = delta, createdAt = now, updatedAt = now,
                ))
            } else {
                val actors = (actorIds + existing.actorIds.split(',').filter { it.isNotBlank() }).distinct().take(3)
                dao.update(existing.copy(
                    actorIds = actors.joinToString(","), count = existing.count + delta, updatedAt = now, read = false,
                    refPostId = refPostId ?: existing.refPostId,
                ))
            }
        }
        val s = settings.current
        if (s.systemNotifications && !AppVisibility.foreground && profileId == s.activeProfileId) {
            notifier.onNewActivity(kind, delta)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(profileFlow: Flow<Long>): Flow<List<NotificationItem>> = profileFlow.flatMapLatest { pid ->
        db.notifications().observe(pid).map { list ->
            val actorIds = list.flatMap { it.actorIds.split(',') }.filter { it.isNotBlank() }.distinct()
            val postIds = list.flatMap { listOfNotNull(it.postId, it.refPostId) }.distinct()
            val bots = actorIds.chunked(500).flatMap { db.bots().getMany(it) }.associateBy { it.id }
            val posts = postIds.chunked(500).flatMap { db.posts().getMany(it) }.associateBy { it.id }
            list.map { n ->
                NotificationItem(
                    entity = n,
                    actors = n.actorIds.split(',').mapNotNull { bots[it] },
                    post = n.postId?.let { posts[it] },
                    ref = n.refPostId?.let { posts[it] },
                )
            }
        }
    }

    suspend fun markAllRead(profileId: Long) = db.notifications().markAllRead(profileId)
}

/** Tracks whether any activity is visible; used to decide on system notifications. */
object AppVisibility {
    @Volatile
    var foreground: Boolean = false
}

fun UserProfileEntity.displayHandle() = "@$handle"
