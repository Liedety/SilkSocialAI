package ai.silksocial.app.data.settings

import kotlinx.serialization.Serializable

enum class AiMode { NONE, CLOUD, LOCAL }

enum class BackgroundMode { REALTIME, ECONOMY }

/** What a model call is for: each purpose can be routed to the cloud provider or the local PC server. */
enum class AiPurpose(val key: String) {
    /** Feed pages, organic posts and lazy bot bios. */
    FEED("feed"),
    /** Replies in threads and under the user's posts. */
    REPLIES("replies"),
    /** Direct messages and message requests. */
    DM("dm"),
    /** Analysis of the user's posts (topics, reach, calls to action). */
    ANALYSIS("analysis"),
    /** Image descriptions (Vision). */
    VISION("vision"),
}

/** Per-profile simulation, promotion and bot-behaviour settings. */
@Serializable
data class ProfileBehavior(
    val temperature: Float = 1.0f,
    val promotionDurationSec: Int = 300,
    val popularity: Float = 1.0f,
    val viralChance: Float = 0.06f,
    val startFollowers: Int = 0,
    val worldPostsPerHour: Int = 12,
    val maxAiRepliesPerPost: Int = 12,
    val replyBackChance: Float = 0.75f,
    val harshness: Int = 1,
    val lengthBias: Float = 0f,
    val botEmoji: Boolean = true,
    val botLanguage: String = "ru",
    val personalization: Float = 0.6f,
    val customStyleRules: String = "",
    val customRulesShare: Float = 1.0f,
    val botsPerPage: Int = 6,
    val ephemeralRetentionHours: Int = 24,
    val internetAvatarShare: Float = 0.6f,
    val botImageShare: Float = 0.25f,
    val imageSourceMode: Int = 0,
    val customImageSites: String = "",
    /** Optional persisted SAF tree URI for picking images from a device folder. */
    val localImageFolderUri: String = "",
    /** Temporary breaking news/event in this world that bots react to in feeds. */
    val worldEvent: String = "",
    val dmIncomingRate: Int = 2,
    val dmInstantReply: Boolean = false,
    val fastMode: Boolean = true,
)

@Serializable
data class ProviderUsage(
    val requests: Long = 0,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
) {
    val totalTokens: Long get() = promptTokens + completionTokens
}

/** All user-tunable settings. Stored as one JSON document in DataStore. */
@Serializable
data class AppSettings(
    val onboardingDone: Boolean = false,
    val activeProfileId: Long = 0,

    // AI routing
    val aiMode: AiMode = AiMode.NONE,
    val providerId: String = "openrouter",
    val customBaseUrl: String = "",
    val textModel: String = "",
    val visionModel: String = "",
    val localUrl: String = "",
    val localVision: Boolean = false,
    val localModelName: String = "",
    val temperature: Float = 1.0f,
    /**
     * Per-purpose routing ([AiPurpose.key] to CLOUD or LOCAL). Missing entries use [aiMode].
     * A route is only used when that backend is configured, otherwise the primary mode is used.
     */
    val aiRoutes: Map<String, AiMode> = emptyMap(),

    // Background
    val backgroundEnabled: Boolean = false,
    val backgroundMode: BackgroundMode = BackgroundMode.ECONOMY,
    val systemNotifications: Boolean = true,

    // Promotion
    /** Time over which a user post gathers its audience. */
    val promotionDurationSec: Int = 300,
    /** Global multiplier of reach: 0.4 low, 1 normal, 2.5 high, 8 celebrity. */
    val popularity: Float = 1.0f,
    /** Base chance (0..1) that a post goes viral. */
    val viralChance: Float = 0.06f,
    val startFollowers: Int = 0,

    // Bot behaviour
    /** Organic posts per hour from saved personas. */
    val worldPostsPerHour: Int = 12,
    val maxAiRepliesPerPost: Int = 12,
    /** Chance (0..1) that the author answers a user comment. */
    val replyBackChance: Float = 0.75f,
    /** 0 kind, 1 balanced, 2 spicy, 3 toxic. */
    val harshness: Int = 1,
    /** -1 shorter .. +1 longer. */
    val lengthBias: Float = 0f,
    val botEmoji: Boolean = true,
    val botLanguage: String = "ru",
    /** 0..1 how much the feed follows the profile interests. */
    val personalization: Float = 0.6f,
    /** Free-form rules written by the user governing posts, replies, images, personas and DMs. */
    val customStyleRules: String = "",
    /** 0.1..1.0 share of bots that follow [customStyleRules] (default 1.0 = all bots). */
    val customRulesShare: Float = 1.0f,

    // World & Media
    val botsPerPage: Int = 6,
    val ephemeralRetentionHours: Int = 24,
    /** 0..1 share of personas with an avatar from the internet. */
    val internetAvatarShare: Float = 0.6f,
    /** 0..0.6 share of bot posts/replies/DMs that attach a topic image from the internet. */
    val botImageShare: Float = 0.25f,
    /** 0 = Auto + custom sites, 1 = Custom sites only, 2 = Auto only. */
    val imageSourceMode: Int = 0,
    /** Comma or newline separated domains/URLs for bot images. */
    val customImageSites: String = "",
    /** Optional persisted SAF tree URI for picking images from a device folder. */
    val localImageFolderUri: String = "",
    /** Temporary breaking news/event in this world that bots react to in feeds. */
    val worldEvent: String = "",

    // Direct Messages (Chats)
    /** 0 = Off, 1 = Rare, 2 = Normal, 3 = Frequent incoming & spontaneous bot DMs. */
    val dmIncomingRate: Int = 2,
    /** If true bots reply immediately in DMs; otherwise with a natural 2-7s typing delay. */
    val dmInstantReply: Boolean = false,

    // Speed
    /** Enables streaming, compact prompts, and disabling hidden reasoning effort when supported. */
    val fastMode: Boolean = true,

    /** Saved per-profile behavior settings so each profile stays isolated. */
    val profilePrefs: Map<Long, ProfileBehavior> = emptyMap(),

    // Usage
    /** 0 means unlimited. */
    val requestsPerHour: Int = 120,
    val usageDay: String = "",
    val requestsToday: Int = 0,
    val tokensToday: Long = 0,
    val promptTokensToday: Long = 0,
    val completionTokensToday: Long = 0,
    val requestsTotal: Long = 0,
    val tokensTotal: Long = 0,
    val promptTokensTotal: Long = 0,
    val completionTokensTotal: Long = 0,
    /** Token & request usage per cloud provider id (and "local"). */
    val providerUsage: Map<String, ProviderUsage> = emptyMap(),

    // App
    /** "system", "ru" or "en". */
    val uiLanguage: String = "system",
    val lastActiveAt: Long = 0,
) {
    fun currentBehavior(): ProfileBehavior = ProfileBehavior(
        temperature = temperature,
        promotionDurationSec = promotionDurationSec,
        popularity = popularity,
        viralChance = viralChance,
        startFollowers = startFollowers,
        worldPostsPerHour = worldPostsPerHour,
        maxAiRepliesPerPost = maxAiRepliesPerPost,
        replyBackChance = replyBackChance,
        harshness = harshness,
        lengthBias = lengthBias,
        botEmoji = botEmoji,
        botLanguage = botLanguage,
        personalization = personalization,
        customStyleRules = customStyleRules,
        customRulesShare = customRulesShare,
        botsPerPage = botsPerPage,
        ephemeralRetentionHours = ephemeralRetentionHours,
        internetAvatarShare = internetAvatarShare,
        botImageShare = botImageShare,
        imageSourceMode = imageSourceMode,
        customImageSites = customImageSites,
        dmIncomingRate = dmIncomingRate,
        dmInstantReply = dmInstantReply,
        fastMode = fastMode,
        worldEvent = worldEvent,
        localImageFolderUri = localImageFolderUri,
    )

    fun withBehavior(b: ProfileBehavior): AppSettings = copy(
        temperature = b.temperature,
        promotionDurationSec = b.promotionDurationSec,
        popularity = b.popularity,
        viralChance = b.viralChance,
        startFollowers = b.startFollowers,
        worldPostsPerHour = b.worldPostsPerHour,
        maxAiRepliesPerPost = b.maxAiRepliesPerPost,
        replyBackChance = b.replyBackChance,
        harshness = b.harshness,
        lengthBias = b.lengthBias,
        botEmoji = b.botEmoji,
        botLanguage = b.botLanguage,
        personalization = b.personalization,
        customStyleRules = b.customStyleRules,
        customRulesShare = b.customRulesShare,
        botsPerPage = b.botsPerPage,
        ephemeralRetentionHours = b.ephemeralRetentionHours,
        internetAvatarShare = b.internetAvatarShare,
        botImageShare = b.botImageShare,
        imageSourceMode = b.imageSourceMode,
        customImageSites = b.customImageSites,
        dmIncomingRate = b.dmIncomingRate,
        dmInstantReply = b.dmInstantReply,
        fastMode = b.fastMode,
        worldEvent = b.worldEvent,
        localImageFolderUri = b.localImageFolderUri,
    )

    /**
     * Switches to [newProfileId], saving the previous profile's settings and restoring
     * [newProfileId]'s own previously saved settings (or clean defaults for a brand-new profile).
     * AI provider/keys, UI language and token counters are preserved.
     */
    fun switchToProfile(newProfileId: Long, resetToDefaults: Boolean = false): AppSettings {
        val updatedMap = profilePrefs.toMutableMap()
        if (activeProfileId > 0 && activeProfileId != newProfileId) {
            updatedMap[activeProfileId] = currentBehavior()
        }
        val target = if (resetToDefaults) {
            updatedMap.remove(newProfileId)
            ProfileBehavior(botLanguage = botLanguage, botsPerPage = if (aiMode == AiMode.LOCAL) botsPerPage else 6)
        } else {
            updatedMap[newProfileId] ?: ProfileBehavior(botLanguage = botLanguage, botsPerPage = if (aiMode == AiMode.LOCAL) botsPerPage else 6)
        }
        return withBehavior(target).copy(activeProfileId = newProfileId, profilePrefs = updatedMap)
    }
}
