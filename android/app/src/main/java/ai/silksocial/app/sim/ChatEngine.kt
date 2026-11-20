package ai.silksocial.app.sim

import ai.silksocial.app.ai.DmHistoryLine
import ai.silksocial.app.ai.JsonExtract
import ai.silksocial.app.ai.Prompts
import ai.silksocial.app.ai.str
import ai.silksocial.app.ai.strList
import ai.silksocial.app.data.db.ChatEntity
import ai.silksocial.app.data.db.ChatMessageEntity
import ai.silksocial.app.data.db.ChatStatus
import ai.silksocial.app.data.db.NotifKind
import ai.silksocial.app.data.db.Persistence
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/** Handles 1-on-1 DM replies (with Vision + optional reaction images) and incoming bot message requests. */
class ChatEngine(private val w: World) {
    private val _typingChats = MutableStateFlow<Set<String>>(emptySet())
    val typingChats: StateFlow<Set<String>> = _typingChats

    @Volatile var openChatId: String? = null

    private fun setTyping(chatId: String, typing: Boolean) {
        _typingChats.value = if (typing) _typingChats.value + chatId else _typingChats.value - chatId
    }

    private fun newMsgId() = "m_" + UUID.randomUUID().toString().replace("-", "").take(18)

    /** Generates a realistic bot response in [chatId], overlapping LLM latency with human-like typing delay. */
    suspend fun replyToChat(chatId: String) {
        val chat = w.db.chats().get(chatId) ?: return
        val bot = w.db.bots().get(chat.botId) ?: return
        val profile = w.db.profiles().get(chat.profileId) ?: w.activeProfile()
        val s = w.settings

        setTyping(chatId, true)
        val startedAt = System.currentTimeMillis()
        val targetDelay = if (s.dmInstantReply) 250L else w.rnd.nextLong(2_200L, 6_500L)

        try {
            val recent = w.db.chatMessages().recent(chatId, 16).asReversed().toMutableList()
            // Describe any undescribed user image right before generating the reply (strict grounding).
            for (idx in recent.indices) {
                val m = recent[idx]
                if (m.fromUser && m.imagePath != null && m.imageDescription.isNullOrBlank() && w.ai.visionAvailable()) {
                    runCatching {
                        val b64 = w.media.base64ForVision(m.imagePath)
                        if (b64 != null) {
                            val desc = w.ai.vision(Prompts.visionSystem(s.botLanguage), Prompts.VISION_USER, b64)
                            val clean = JsonExtract.clean(desc).take(600)
                            if (clean.isNotBlank()) {
                                w.db.chatMessages().setImageDescription(m.id, clean)
                                recent[idx] = m.copy(imageDescription = clean)
                            }
                        }
                    }
                }
            }

            val historyLines = recent.map { m ->
                val imgDesc = when {
                    !m.imageDescription.isNullOrBlank() -> m.imageDescription
                    m.imagePath != null -> "image attached, visual contents unavailable — DO NOT guess or invent details"
                    else -> null
                }
                DmHistoryLine(fromUser = m.fromUser, text = m.text, imageDescription = imgDesc)
            }

            val ctx = w.promptContext(profile)
            val persona = w.existingPersona(bot, withRecent = false)
            val allowImg = s.botImageShare > 0.01f
            val raw = w.ai.text(
                Prompts.system(ctx),
                Prompts.dmReply(ctx, persona, historyLines, allowImg),
                json = true,
                maxTokens = 450,
            )
            val obj = JsonExtract.firstObject(raw)
            val texts = buildList {
                obj?.strList("messages")?.forEach { add(w.cleanText(it, 800)) }
                if (isEmpty()) {
                    val single = obj?.str("text") ?: obj?.str("message") ?: obj?.str("reply") ?: w.cleanText(raw, 600)
                    if (single.isNotBlank() && !single.startsWith("{")) add(single)
                }
            }.filter { it.isNotBlank() }.take(2)

            if (texts.isEmpty()) return

            val imgQuery = if (allowImg) obj?.str("image_query") else null
            val imageUrl = if (!imgQuery.isNullOrBlank() && w.rnd.nextFloat() < (s.botImageShare * 1.1f).coerceAtMost(0.55f)) {
                w.mediaSearch.findTopicImage(imgQuery, s.imageSourceMode, s.customImageSites, w.rnd, preferGif = imgQuery.contains("gif", true) || imgQuery.contains("meme", true))
            } else null

            // Respect human-like typing delay minus time already spent waiting on the LLM.
            val elapsed = System.currentTimeMillis() - startedAt
            if (elapsed < targetDelay) delay(targetDelay - elapsed)

            val isCurrentlyOpen = openChatId == chatId
            var lastPreview = ""
            var lastTime = System.currentTimeMillis()
            texts.forEachIndexed { idx, msgText ->
                if (idx > 0) delay(w.rnd.nextLong(900L, 1_900L))
                val now = System.currentTimeMillis()
                val attachUrl = if (idx == texts.lastIndex) imageUrl else null
                val msg = ChatMessageEntity(
                    id = newMsgId(),
                    chatId = chatId,
                    fromUser = false,
                    text = msgText,
                    imagePath = attachUrl,
                    imageDescription = if (attachUrl != null) imgQuery else null,
                    createdAt = now,
                )
                w.db.chatMessages().insert(msg)
                lastPreview = msgText
                lastTime = now
            }

            val latestChat = w.db.chats().get(chatId) ?: return
            val unreadDelta = if (isCurrentlyOpen) 0 else texts.size
            w.db.chats().update(
                latestChat.copy(
                    lastMessageText = lastPreview.ifBlank { if (imageUrl != null) "Фото" else "" }.take(120),
                    lastMessageAt = lastTime,
                    unreadCount = if (isCurrentlyOpen) 0 else latestChat.unreadCount + unreadDelta,
                )
            )
            w.db.bots().promote(bot.id, Persistence.SAVED, lastTime)
            // Keep brief DM memory on the bot.
            val lastUserMsg = recent.lastOrNull { it.fromUser }?.text?.take(60) ?: ""
            if (lastUserMsg.isNotBlank()) {
                val note = "DM with user: they wrote \"$lastUserMsg\"; you replied \"${lastPreview.take(60)}\". " + bot.relationNote
                w.db.bots().setRelationNote(bot.id, note.take(400))
            }
            if (!isCurrentlyOpen) {
                w.notifications.push(chat.profileId, NotifKind.DM, "dm:$chatId", null, null, listOf(bot.id))
            }
        } finally {
            setTyping(chatId, false)
        }
    }

    /** Picks a random bot from the active profile's world to initiate a cold DM (message request) or follow-up. */
    suspend fun sendIncomingDm(profileId: Long) {
        val profile = w.db.profiles().get(profileId) ?: return
        val s = w.settings
        val existingBotIds = w.db.chats().chatBotIds(profileId).toSet()
        val pool = w.db.bots().random(profileId, 30).filter { it.id !in existingBotIds }
        val bot = pool.firstOrNull() ?: return
        val followed = w.db.follows().followedIds(profileId).toSet()
        val isFollower = bot.id in followed

        val ctx = w.promptContext(profile)
        val persona = w.existingPersona(bot, withRecent = false)
        val raw = w.ai.text(
            Prompts.system(ctx),
            Prompts.dmOpener(ctx, persona, isFollower),
            json = true,
            maxTokens = 300,
        )
        val obj = JsonExtract.firstObject(raw)
        val text = w.cleanText(obj?.str("text") ?: obj?.str("message") ?: "", 500)
        if (text.isBlank()) return

        val now = System.currentTimeMillis()
        val chatId = "c_${profileId}_${bot.id}"
        // Followed bots go straight to active chats; strangers arrive as a message request!
        val status = if (isFollower) ChatStatus.ACTIVE else ChatStatus.REQUEST
        val chat = ChatEntity(
            id = chatId,
            profileId = profileId,
            botId = bot.id,
            status = status,
            lastMessageText = text.take(120),
            lastMessageAt = now,
            unreadCount = 1,
            createdAt = now,
        )
        if (w.db.chats().insert(chat) <= 0L) return

        val imgQuery = if (s.botImageShare > 0.01f) obj?.str("image_query") else null
        val imageUrl = if (!imgQuery.isNullOrBlank() && w.rnd.nextFloat() < s.botImageShare) {
            w.mediaSearch.findTopicImage(imgQuery, s.imageSourceMode, s.customImageSites, w.rnd)
        } else null

        w.db.chatMessages().insert(
            ChatMessageEntity(
                id = newMsgId(),
                chatId = chatId,
                fromUser = false,
                text = text,
                imagePath = imageUrl,
                imageDescription = if (imageUrl != null) imgQuery else null,
                createdAt = now,
            )
        )
        w.db.bots().promote(bot.id, Persistence.SAVED, now)
        w.notifications.push(profileId, NotifKind.DM, "dm:$chatId", null, null, listOf(bot.id))
    }
}
