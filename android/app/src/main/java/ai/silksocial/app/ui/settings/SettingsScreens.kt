package ai.silksocial.app.ui.settings

import ai.silksocial.app.R
import ai.silksocial.app.ai.ProviderCatalog
import ai.silksocial.app.data.settings.AiMode
import ai.silksocial.app.data.settings.AppSettings
import ai.silksocial.app.data.settings.BackgroundMode
import ai.silksocial.app.ui.components.BotAvatar
import ai.silksocial.app.ui.components.ButtonStyle
import ai.silksocial.app.ui.components.CenteredMessage
import ai.silksocial.app.ui.components.Divider
import ai.silksocial.app.ui.components.Field
import ai.silksocial.app.ui.components.Format
import ai.silksocial.app.ui.components.IconAction
import ai.silksocial.app.ui.components.PillButton
import ai.silksocial.app.ui.components.SectionHeader
import ai.silksocial.app.ui.components.Segmented
import ai.silksocial.app.ui.components.SettingRow
import ai.silksocial.app.ui.components.SliderRow
import ai.silksocial.app.ui.components.SwitchRow
import ai.silksocial.app.ui.components.TopBar
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.nav.Routes
import ai.silksocial.app.ui.onboarding.probeLocal
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.ChevronRight
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Trash2
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(nav: Nav) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val s by app.settings.state.collectAsStateWithLifecycle()
    val savedBots by app.social.savedBots().collectAsStateWithLifecycle(emptyList())

    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var confirmWorldReset by remember { mutableStateOf(false) }
    var confirmFullReset by remember { mutableStateOf(false) }

    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun update(block: (AppSettings) -> AppSettings) {
        scope.launch { app.settings.update(block) }
    }

    fun updateBackground(block: (AppSettings) -> AppSettings) {
        scope.launch {
            app.settings.update(block)
            app.background.apply()
        }
    }

    val durationPresets = listOf(5, 60, 300, 1800, 10800)
    val durationLabels = listOf(
        stringResource(R.string.speed_instant),
        stringResource(R.string.speed_1m),
        stringResource(R.string.speed_5m),
        stringResource(R.string.speed_30m),
        stringResource(R.string.speed_3h),
    )
    val popularityPresets = listOf(0.4f, 1.0f, 2.5f, 8.0f)
    val popularityLabels = listOf(
        stringResource(R.string.pop_low),
        stringResource(R.string.pop_normal),
        stringResource(R.string.pop_high),
        stringResource(R.string.pop_celebrity),
    )

    Column(Modifier.fillMaxSize().background(Palette.Black).navigationBarsPadding().imePadding()) {
        TopBar(stringResource(R.string.settings_title), onBack = nav::back)
        LazyColumn(Modifier.fillMaxSize()) {
            // ---- AI ----
            item {
                SectionHeader(stringResource(R.string.sec_ai))
                val aiSummary = when (s.aiMode) {
                    AiMode.CLOUD -> "${ProviderCatalog.byId(s.providerId).name} · ${s.textModel.ifBlank { "-" }}" +
                        if (s.visionModel.isNotBlank()) "\nVision: ${s.visionModel}" else ""
                    AiMode.LOCAL -> "${s.localUrl.ifBlank { "-" }}\n" +
                        "${s.localModelName.ifBlank { "-" }} · " +
                        stringResource(if (s.localVision) R.string.vision_yes else R.string.vision_no)
                    AiMode.NONE -> stringResource(R.string.not_configured)
                }
                SettingRow(
                    stringResource(R.string.ai_provider_models),
                    aiSummary,
                    onClick = { nav.go(Routes.mode(true)) },
                ) { Icon(Lucide.ChevronRight, null, tint = Palette.Secondary, modifier = Modifier.size(18.dp)) }

                if (s.aiMode == AiMode.CLOUD) {
                    val provName = ProviderCatalog.byId(s.providerId).name
                    val usage = s.providerUsage[s.providerId]
                    val total = usage?.totalTokens ?: s.tokensTotal
                    val prompt = usage?.promptTokens ?: s.promptTokensTotal
                    val completion = usage?.completionTokens ?: s.completionTokensTotal
                    val reqs = usage?.requests ?: s.requestsTotal
                    SettingRow(
                        title = stringResource(R.string.provider_tokens_title, provName),
                        subtitle = stringResource(
                            R.string.provider_tokens_detail,
                            Format.compact(context, total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()),
                            Format.compact(context, prompt.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()),
                            Format.compact(context, completion.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()),
                            reqs.toInt(),
                        ),
                    ) {
                        Text(
                            stringResource(R.string.reset_action),
                            style = TextStyles.small.copy(color = Palette.White),
                            modifier = Modifier.clickable {
                                update {
                                    it.copy(
                                        providerUsage = it.providerUsage - it.providerId,
                                        requestsToday = 0,
                                        tokensToday = 0,
                                        promptTokensToday = 0,
                                        completionTokensToday = 0,
                                        requestsTotal = 0,
                                        tokensTotal = 0,
                                        promptTokensTotal = 0,
                                        completionTokensTotal = 0,
                                    )
                                }
                            }.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                }

                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    PillButton(
                        stringResource(R.string.check_connection),
                        style = ButtonStyle.OUTLINED,
                        height = 34.dp,
                        enabled = !testing && app.ai.isConfigured(s),
                        onClick = {
                            testing = true; testResult = null
                            scope.launch {
                                testResult = try {
                                    if (s.aiMode == AiMode.LOCAL) {
                                        val info = probeLocal(app, s.localUrl)
                                        app.settings.update { it.copy(localVision = info.vision, localModelName = info.model ?: it.localModelName) }
                                        context.getString(R.string.test_ok_local, info.model ?: "-")
                                    } else {
                                        val p = ProviderCatalog.byId(s.providerId)
                                        val list = app.ai.clientFor(p, app.keys.get(p.id), s.customBaseUrl).listModels()
                                        context.getString(R.string.test_ok_cloud, list.size)
                                    }
                                } catch (e: Exception) {
                                    context.getString(R.string.ai_error, e.message ?: e.javaClass.simpleName)
                                } finally {
                                    testing = false
                                }
                            }
                        },
                    )
                    if (testResult != null) {
                        Text(testResult!!, style = TextStyles.small.copy(color = Palette.White), modifier = Modifier.padding(start = 12.dp))
                    }
                }

                var temp by remember(s.temperature) { mutableFloatStateOf(s.temperature) }
                SliderRow(
                    stringResource(R.string.temperature),
                    String.format(Locale.US, "%.2f", temp),
                    temp, 0.2f..1.5f,
                    subtitle = stringResource(R.string.temperature_desc),
                    onChange = { temp = it },
                    onChangeFinished = { update { it.copy(temperature = (temp * 20).roundToInt() / 20f) } },
                )

                SwitchRow(
                    stringResource(R.string.fast_mode_title),
                    stringResource(R.string.fast_mode_desc),
                    s.fastMode,
                ) { v ->
                    update { it.copy(fastMode = v) }
                    app.engine.retryNow()
                }
                Divider()
            }

            // ---- Background ----
            item {
                SectionHeader(stringResource(R.string.sec_background))
                SwitchRow(
                    stringResource(R.string.bg_enable),
                    stringResource(R.string.bg_enable_desc),
                    s.backgroundEnabled,
                ) { enabled ->
                    if (enabled && Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    updateBackground { it.copy(backgroundEnabled = enabled) }
                }
                if (s.backgroundEnabled) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(stringResource(R.string.bg_mode), style = TextStyles.body, modifier = Modifier.padding(bottom = 8.dp))
                        Segmented(
                            listOf(stringResource(R.string.bg_economy), stringResource(R.string.bg_realtime)),
                            if (s.backgroundMode == BackgroundMode.ECONOMY) 0 else 1,
                            { idx -> updateBackground { it.copy(backgroundMode = if (idx == 0) BackgroundMode.ECONOMY else BackgroundMode.REALTIME) } },
                        )
                        Text(
                            stringResource(if (s.backgroundMode == BackgroundMode.ECONOMY) R.string.bg_economy_desc else R.string.bg_realtime_desc),
                            style = TextStyles.small, modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                SwitchRow(
                    stringResource(R.string.sys_notifications),
                    stringResource(R.string.sys_notifications_desc),
                    s.systemNotifications,
                ) { v ->
                    if (v && Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    update { it.copy(systemNotifications = v) }
                }
                Divider()
            }

            // ---- Promotion ----
            item {
                SectionHeader(stringResource(R.string.sec_promotion))
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.promo_speed), style = TextStyles.body, modifier = Modifier.padding(bottom = 8.dp))
                    val presetIdx = durationPresets.indexOfFirst { it == s.promotionDurationSec }
                    Segmented(durationLabels, presetIdx, { idx ->
                        update { it.copy(promotionDurationSec = durationPresets[idx]) }
                    })
                }
                var customDur by remember(s.promotionDurationSec) { mutableFloatStateOf(s.promotionDurationSec.toFloat().coerceIn(5f, 10800f)) }
                SliderRow(
                    stringResource(R.string.promo_custom_duration),
                    formatSeconds(context, customDur.roundToInt()),
                    customDur, 5f..10800f,
                    onChange = { customDur = it },
                    onChangeFinished = { update { it.copy(promotionDurationSec = customDur.roundToInt()) } },
                )

                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.popularity), style = TextStyles.body, modifier = Modifier.padding(bottom = 8.dp))
                    val popIdx = popularityPresets.indices.minByOrNull { kotlin.math.abs(popularityPresets[it] - s.popularity) } ?: 1
                    Segmented(popularityLabels, popIdx, { idx ->
                        update { it.copy(popularity = popularityPresets[idx]) }
                    })
                }

                var viral by remember(s.viralChance) { mutableFloatStateOf(s.viralChance) }
                SliderRow(
                    stringResource(R.string.viral_chance),
                    "${(viral * 100).roundToInt()}%",
                    viral, 0f..0.3f,
                    onChange = { viral = it },
                    onChangeFinished = { update { it.copy(viralChance = (viral * 100).roundToInt() / 100f) } },
                )

                var startF by remember(s.startFollowers) { mutableFloatStateOf(s.startFollowers.toFloat()) }
                SliderRow(
                    stringResource(R.string.start_followers),
                    startF.roundToInt().toString(),
                    startF, 0f..500f,
                    onChange = { startF = it },
                    onChangeFinished = { update { it.copy(startFollowers = startF.roundToInt()) } },
                )
                Divider()
            }

            // ---- Bot behaviour ----
            item {
                SectionHeader(stringResource(R.string.sec_bots))
                var postsHr by remember(s.worldPostsPerHour) { mutableFloatStateOf(s.worldPostsPerHour.toFloat()) }
                SliderRow(
                    stringResource(R.string.world_activity),
                    stringResource(R.string.per_hour_fmt, postsHr.roundToInt()),
                    postsHr, 0f..60f,
                    onChange = { postsHr = it },
                    onChangeFinished = { update { it.copy(worldPostsPerHour = postsHr.roundToInt()) } },
                )

                var maxRep by remember(s.maxAiRepliesPerPost) { mutableFloatStateOf(s.maxAiRepliesPerPost.toFloat()) }
                SliderRow(
                    stringResource(R.string.max_ai_replies),
                    maxRep.roundToInt().toString(),
                    maxRep, 2f..30f,
                    onChange = { maxRep = it },
                    onChangeFinished = { update { it.copy(maxAiRepliesPerPost = maxRep.roundToInt()) } },
                )

                var replyBack by remember(s.replyBackChance) { mutableFloatStateOf(s.replyBackChance) }
                SliderRow(
                    stringResource(R.string.reply_back_chance),
                    "${(replyBack * 100).roundToInt()}%",
                    replyBack, 0f..1f,
                    onChange = { replyBack = it },
                    onChangeFinished = { update { it.copy(replyBackChance = (replyBack * 20).roundToInt() / 20f) } },
                )

                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.audience_temp), style = TextStyles.body, modifier = Modifier.padding(bottom = 8.dp))
                    val audIdx = s.harshness.coerceIn(0, 3)
                    Segmented(
                        listOf(
                            stringResource(R.string.aud_kind),
                            stringResource(R.string.aud_balanced),
                            stringResource(R.string.aud_spicy),
                            stringResource(R.string.aud_toxic),
                        ),
                        audIdx,
                        { idx -> update { it.copy(harshness = idx) } },
                    )
                    Text(
                        stringResource(
                            when (audIdx) {
                                0 -> R.string.aud_kind_desc
                                2 -> R.string.aud_spicy_desc
                                3 -> R.string.aud_toxic_desc
                                else -> R.string.aud_balanced_desc
                            }
                        ),
                        style = TextStyles.small,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                var lenBias by remember(s.lengthBias) { mutableFloatStateOf(s.lengthBias) }
                SliderRow(
                    stringResource(R.string.length_bias),
                    when {
                        lenBias < -0.25f -> stringResource(R.string.length_shorter)
                        lenBias > 0.25f -> stringResource(R.string.length_longer)
                        else -> stringResource(R.string.length_balanced)
                    },
                    lenBias, -1f..1f,
                    onChange = { lenBias = it },
                    onChangeFinished = { update { it.copy(lengthBias = (lenBias * 10).roundToInt() / 10f) } },
                )

                SwitchRow(stringResource(R.string.bot_emoji), stringResource(R.string.bot_emoji_desc), s.botEmoji) { v ->
                    update { it.copy(botEmoji = v) }
                }

                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.bot_language), style = TextStyles.body, modifier = Modifier.padding(bottom = 8.dp))
                    Segmented(listOf("Русский", "English"), if (s.botLanguage == "en") 1 else 0, { idx ->
                        update { it.copy(botLanguage = if (idx == 1) "en" else "ru") }
                    })
                }

                var pers by remember(s.personalization) { mutableFloatStateOf(s.personalization) }
                SliderRow(
                    stringResource(R.string.personalization),
                    "${(pers * 100).roundToInt()}%",
                    pers, 0f..1f,
                    onChange = { pers = it },
                    onChangeFinished = { update { it.copy(personalization = (pers * 20).roundToInt() / 20f) } },
                )

                var customRules by remember(s.activeProfileId) { mutableStateOf(s.customStyleRules) }
                LaunchedEffect(s.activeProfileId, s.customStyleRules) {
                    if (customRules != s.customStyleRules && customRules.isEmpty()) {
                        customRules = s.customStyleRules
                    }
                }
                LaunchedEffect(customRules) {
                    if (customRules != s.customStyleRules) {
                        kotlinx.coroutines.delay(450)
                        update { it.copy(customStyleRules = customRules.trim()) }
                    }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Field(
                        value = customRules,
                        onValueChange = { customRules = it },
                        label = stringResource(R.string.custom_rules_label),
                        placeholder = stringResource(R.string.custom_rules_placeholder),
                        singleLine = false,
                        minLines = 3,
                        maxLength = 1200,
                        supporting = stringResource(R.string.custom_rules_desc),
                    )
                }
                if (customRules.isNotBlank()) {
                    var rulesShare by remember(s.customRulesShare) { mutableFloatStateOf(s.customRulesShare.coerceIn(0.1f, 1f)) }
                    SliderRow(
                        stringResource(R.string.custom_rules_share),
                        if (rulesShare >= 0.95f) stringResource(R.string.custom_rules_all) else "${(rulesShare * 100).roundToInt()}%",
                        rulesShare, 0.1f..1f,
                        steps = 8,
                        onChange = { rulesShare = it },
                        onChangeFinished = { update { it.copy(customRulesShare = (rulesShare * 10).roundToInt() / 10f) } },
                    )
                }
                Divider()
            }

            // ---- World ----
            item {
                SectionHeader(stringResource(R.string.sec_world))
                var perPage by remember(s.botsPerPage) { mutableFloatStateOf(s.botsPerPage.toFloat().coerceIn(2f, 12f)) }
                SliderRow(
                    stringResource(R.string.bots_per_page),
                    perPage.roundToInt().toString(),
                    perPage, 2f..12f, steps = 9,
                    onChange = { perPage = it },
                    onChangeFinished = { update { it.copy(botsPerPage = perPage.roundToInt()) } },
                )

                var retention by remember(s.ephemeralRetentionHours) { mutableFloatStateOf(s.ephemeralRetentionHours.toFloat()) }
                SliderRow(
                    stringResource(R.string.ephemeral_retention),
                    stringResource(R.string.hours_fmt, retention.roundToInt()),
                    retention, 1f..168f,
                    onChange = { retention = it },
                    onChangeFinished = { update { it.copy(ephemeralRetentionHours = retention.roundToInt()) } },
                )

                var avatarShare by remember(s.internetAvatarShare) { mutableFloatStateOf(s.internetAvatarShare) }
                SliderRow(
                    stringResource(R.string.internet_avatars),
                    "${(avatarShare * 100).roundToInt()}%",
                    avatarShare, 0f..1f,
                    subtitle = stringResource(R.string.internet_avatars_desc),
                    onChange = { avatarShare = it },
                    onChangeFinished = { update { it.copy(internetAvatarShare = (avatarShare * 20).roundToInt() / 20f) } },
                )

                var botImgShare by remember(s.botImageShare) { mutableFloatStateOf(s.botImageShare.coerceIn(0f, 0.6f)) }
                SliderRow(
                    stringResource(R.string.bot_images_share),
                    "${(botImgShare * 100).roundToInt()}%",
                    botImgShare, 0f..0.6f,
                    subtitle = stringResource(R.string.bot_images_share_desc),
                    onChange = { botImgShare = it },
                    onChangeFinished = { update { it.copy(botImageShare = (botImgShare * 20).roundToInt() / 20f) } },
                )

                if (botImgShare > 0.01f) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(stringResource(R.string.image_source_mode), style = TextStyles.body, modifier = Modifier.padding(bottom = 8.dp))
                        Segmented(
                            listOf(
                                stringResource(R.string.img_src_auto_custom),
                                stringResource(R.string.img_src_custom_only),
                                stringResource(R.string.img_src_auto_only),
                            ),
                            s.imageSourceMode.coerceIn(0, 2),
                            { idx -> update { it.copy(imageSourceMode = idx) } },
                        )
                    }
                    if (s.imageSourceMode != 2) {
                        var customSites by remember(s.activeProfileId) { mutableStateOf(s.customImageSites) }
                        LaunchedEffect(s.activeProfileId) { customSites = s.customImageSites }
                        LaunchedEffect(customSites) {
                            if (customSites != s.customImageSites) {
                                kotlinx.coroutines.delay(450)
                                update { it.copy(customImageSites = customSites.trim()) }
                            }
                        }
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Field(
                                value = customSites,
                                onValueChange = { customSites = it },
                                label = stringResource(R.string.custom_image_sites),
                                placeholder = "unsplash.com, pinterest.com, reddit.com, safebooru.org",
                                singleLine = false,
                                minLines = 2,
                                maxLength = 500,
                                supporting = stringResource(R.string.custom_image_sites_desc),
                            )
                        }
                    }
                }

                SettingRow(
                    stringResource(R.string.saved_bots),
                    stringResource(R.string.saved_bots_count, savedBots.size),
                    onClick = { nav.go(Routes.SAVED_BOTS) },
                ) { Icon(Lucide.ChevronRight, null, tint = Palette.Secondary, modifier = Modifier.size(18.dp)) }

                SettingRow(stringResource(R.string.reset_world), stringResource(R.string.reset_world_desc), onClick = { confirmWorldReset = true })
                SettingRow(stringResource(R.string.reset_all), stringResource(R.string.reset_all_desc), onClick = { confirmFullReset = true })
                Divider()
            }

            // ---- Direct Messages (Chats) ----
            item {
                SectionHeader(stringResource(R.string.sec_chats))
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.dm_incoming_rate), style = TextStyles.body, modifier = Modifier.padding(bottom = 8.dp))
                    Segmented(
                        listOf(
                            stringResource(R.string.dm_rate_off),
                            stringResource(R.string.dm_rate_rare),
                            stringResource(R.string.dm_rate_normal),
                            stringResource(R.string.dm_rate_frequent),
                        ),
                        s.dmIncomingRate.coerceIn(0, 3),
                        { idx -> update { it.copy(dmIncomingRate = idx) } },
                    )
                    Text(stringResource(R.string.dm_incoming_rate_desc), style = TextStyles.small, modifier = Modifier.padding(top = 6.dp))
                }
                SwitchRow(
                    stringResource(R.string.dm_instant_reply),
                    stringResource(R.string.dm_instant_reply_desc),
                    s.dmInstantReply,
                ) { v -> update { it.copy(dmInstantReply = v) } }
                Divider()
            }

            // ---- Usage ----
            item {
                SectionHeader(stringResource(R.string.sec_usage))
                var reqLimit by remember(s.requestsPerHour) { mutableFloatStateOf(s.requestsPerHour.toFloat()) }
                SliderRow(
                    stringResource(R.string.requests_per_hour),
                    if (reqLimit.roundToInt() == 0) stringResource(R.string.unlimited) else reqLimit.roundToInt().toString(),
                    reqLimit, 0f..500f,
                    onChange = { reqLimit = it },
                    onChangeFinished = {
                        val v = reqLimit.roundToInt()
                        update { it.copy(requestsPerHour = if (v < 10) 0 else (v / 10) * 10) }
                    },
                )
                SettingRow(
                    stringResource(R.string.usage_today),
                    stringResource(R.string.usage_fmt, s.requestsToday, Format.compact(context, s.tokensToday.toInt())),
                )
                SettingRow(
                    stringResource(R.string.usage_total),
                    stringResource(R.string.usage_fmt, s.requestsTotal.toInt(), Format.compact(context, s.tokensTotal.toInt())),
                )
                Divider()
            }

            // ---- App ----
            item {
                SectionHeader(stringResource(R.string.sec_app))
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.ui_language), style = TextStyles.body, modifier = Modifier.padding(bottom = 8.dp))
                    val langIdx = when (s.uiLanguage) { "ru" -> 1; "en" -> 2; else -> 0 }
                    Segmented(listOf(stringResource(R.string.lang_system), "Русский", "English"), langIdx, { idx ->
                        val code = when (idx) { 1 -> "ru"; 2 -> "en"; else -> "system" }
                        update { it.copy(uiLanguage = code) }
                        val locales = if (code == "system") LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(code)
                        AppCompatDelegate.setApplicationLocales(locales)
                    })
                }
                SettingRow(stringResource(R.string.version_label), "1.0.0")
                Spacer(Modifier.height(48.dp))
            }
        }
    }

    if (confirmWorldReset) {
        ConfirmDialog(
            title = stringResource(R.string.reset_world),
            body = stringResource(R.string.reset_world_confirm),
            confirmLabel = stringResource(R.string.reset_action),
            onDismiss = { confirmWorldReset = false },
            onConfirm = {
                confirmWorldReset = false
                scope.launch {
                    app.social.resetWorld()
                    nav.goClear(Routes.GENESIS)
                }
            },
        )
    }

    if (confirmFullReset) {
        ConfirmDialog(
            title = stringResource(R.string.reset_all),
            body = stringResource(R.string.reset_all_confirm),
            confirmLabel = stringResource(R.string.reset_action),
            onDismiss = { confirmFullReset = false },
            onConfirm = {
                confirmFullReset = false
                scope.launch {
                    app.social.resetAll()
                    app.background.apply()
                    nav.goClear(Routes.mode(false))
                }
            },
        )
    }
}

@Composable
private fun ConfirmDialog(title: String, body: String, confirmLabel: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Surface,
        titleContentColor = Palette.White,
        textContentColor = Palette.Secondary,
        title = { Text(title, style = TextStyles.title) },
        text = { Text(body, style = TextStyles.bodySecondary) },
        confirmButton = { PillButton(confirmLabel, height = 36.dp, onClick = onConfirm) },
        dismissButton = { PillButton(stringResource(R.string.cancel), style = ButtonStyle.TEXT, height = 36.dp, onClick = onDismiss) },
    )
}

private fun formatSeconds(context: android.content.Context, sec: Int): String = when {
    sec < 60 -> context.getString(R.string.sec_fmt, sec)
    sec < 3600 -> context.getString(R.string.time_minutes, sec / 60)
    else -> context.getString(R.string.time_hours, sec / 3600)
}

@Composable
fun SavedBotsScreen(nav: Nav) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val bots by app.social.savedBots().collectAsStateWithLifecycle(emptyList())

    Column(Modifier.fillMaxSize().background(Palette.Black).navigationBarsPadding().imePadding()) {
        TopBar(stringResource(R.string.saved_bots), onBack = nav::back)
        LazyColumn(Modifier.fillMaxSize()) {
            if (bots.isEmpty()) {
                item { CenteredMessage(stringResource(R.string.saved_bots_empty), stringResource(R.string.saved_bots_empty_desc)) }
            }
            items(bots, key = { it.id }) { bot ->
                Row(
                    Modifier.fillMaxWidth().clickable { nav.go(Routes.bot(bot.id)) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BotAvatar(bot, 42.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(bot.name, style = TextStyles.name, maxLines = 1)
                        Text("@${bot.handle}", style = TextStyles.small, maxLines = 1)
                    }
                    IconAction(Lucide.Trash2, { scope.launch { app.social.forgetBot(bot.id) } }, size = 18.dp, tint = Palette.Secondary)
                }
                Divider()
            }
            item { Spacer(Modifier.height(48.dp)) }
        }
    }
}
