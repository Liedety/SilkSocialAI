package ai.silksocial.app.ui.explore

import ai.silksocial.app.R
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.PostRow
import ai.silksocial.app.ui.components.BotAvatar
import ai.silksocial.app.ui.components.CenteredMessage
import ai.silksocial.app.ui.components.Divider
import ai.silksocial.app.ui.components.Field
import ai.silksocial.app.ui.components.IconAction
import ai.silksocial.app.ui.components.PillButton
import ai.silksocial.app.ui.components.PostActions
import ai.silksocial.app.ui.components.PostCard
import ai.silksocial.app.ui.components.ProfileAvatar
import ai.silksocial.app.ui.components.SectionHeader
import ai.silksocial.app.ui.components.TopBar
import ai.silksocial.app.ui.components.UnderlineTabs
import ai.silksocial.app.ui.components.ButtonStyle
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.nav.Routes
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.BadgeCheck
import com.composables.icons.lucide.Globe
import com.composables.icons.lucide.Hash
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Pencil
import com.composables.icons.lucide.Search
import com.composables.icons.lucide.Settings
import com.composables.icons.lucide.UserPlus
import com.composables.icons.lucide.VolumeX
import com.composables.icons.lucide.X
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExploreScreen(
    nav: Nav,
    actions: PostActions,
    initialQuery: String = "",
    showBack: Boolean = false,
) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val profile by app.social.activeProfile.collectAsStateWithLifecycle(null)
    val settings by app.settings.state.collectAsStateWithLifecycle()

    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    var searchTab by rememberSaveable { mutableIntStateOf(0) }
    var trends by remember { mutableStateOf<List<String>>(emptyList()) }
    var exploreBots by remember { mutableStateOf<List<BotEntity>>(emptyList()) }
    var postResults by remember { mutableStateOf<List<PostRow>>(emptyList()) }
    var botResults by remember { mutableStateOf<List<BotEntity>>(emptyList()) }
    var showWorldEventDialog by remember { mutableStateOf(false) }

    LaunchedEffect(query, profile?.id) {
        val q = query.trim()
        if (q.isEmpty()) {
            trends = app.social.trendingTopics(14)
            exploreBots = app.social.explorePeople(18)
            postResults = emptyList()
            botResults = emptyList()
        } else {
            delay(180)
            postResults = app.social.searchPosts(q)
            botResults = app.social.searchBots(q)
        }
    }

    Column(Modifier.fillMaxSize().background(Palette.Black)) {
        if (showBack) {
            TopBar(
                title = stringResource(R.string.explore_title),
                onBack = nav::back,
                actions = {
                    IconAction(Lucide.UserPlus, { nav.go(Routes.botEditor()) })
                },
            )
        } else {
            Column(Modifier.statusBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.clickable { profile?.let { nav.go(Routes.profile(it.id)) } }) { ProfileAvatar(profile, 32.dp) }
                    Text(
                        stringResource(R.string.explore_title),
                        style = TextStyles.title,
                        modifier = Modifier.weight(1f).padding(start = 16.dp),
                    )
                    IconAction(Lucide.UserPlus, { nav.go(Routes.botEditor()) })
                    IconAction(Lucide.Settings, { nav.go(Routes.SETTINGS) })
                }
                Divider()
            }
        }

        // Monochrome search bar.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .height(42.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Palette.Surface)
                .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(22.dp))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Lucide.Search, null, tint = Palette.Secondary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(stringResource(R.string.explore_search_hint), style = TextStyles.bodySecondary, maxLines = 1)
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyles.body,
                    cursorBrush = SolidColor(Palette.White),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    Modifier.size(28.dp).clickable { query = "" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Lucide.X, null, tint = Palette.Secondary, modifier = Modifier.size(16.dp))
                }
            }
        }

        if (query.isBlank()) {
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    WorldEventCard(
                        eventText = settings.worldEvent,
                        onEdit = { showWorldEventDialog = true },
                    )
                }

                if (trends.isNotEmpty()) {
                    item {
                        SectionHeader(stringResource(R.string.explore_trends_title))
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            trends.forEach { tag ->
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(Palette.Surface)
                                        .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(50))
                                        .clickable { query = "#$tag"; searchTab = 0 }
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Lucide.Hash, null, tint = Palette.Secondary, modifier = Modifier.size(13.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(tag, style = TextStyles.label)
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Divider()
                    }
                }

                item {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.explore_people_title), style = TextStyles.title, modifier = Modifier.weight(1f))
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .border(BorderStroke(0.5.dp, Palette.Outline), RoundedCornerShape(50))
                                .clickable { nav.go(Routes.botEditor()) }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Lucide.UserPlus, null, tint = Palette.White, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.create_bot_action), style = TextStyles.label)
                        }
                    }
                }

                if (exploreBots.isEmpty()) {
                    item {
                        CenteredMessage(stringResource(R.string.saved_bots_empty))
                    }
                } else {
                    items(exploreBots, key = { it.id }) { bot ->
                        ExploreBotRow(bot) { nav.go(Routes.bot(bot.id)) }
                        Divider()
                    }
                }
                item { Spacer(Modifier.height(64.dp)) }
            }
        } else {
            UnderlineTabs(
                listOf(
                    stringResource(R.string.search_tab_posts),
                    stringResource(R.string.search_tab_people),
                ),
                searchTab,
                { searchTab = it },
            )
            LazyColumn(Modifier.fillMaxSize()) {
                if (searchTab == 0) {
                    if (postResults.isEmpty()) {
                        item { CenteredMessage(stringResource(R.string.search_no_posts)) }
                    } else {
                        items(postResults, key = { it.post.id }) { row ->
                            PostCard(row, actions)
                        }
                    }
                } else {
                    if (botResults.isEmpty()) {
                        item { CenteredMessage(stringResource(R.string.search_no_people)) }
                    } else {
                        items(botResults, key = { it.id }) { bot ->
                            ExploreBotRow(bot) { nav.go(Routes.bot(bot.id)) }
                            Divider()
                        }
                    }
                }
                item { Spacer(Modifier.height(64.dp)) }
            }
        }
    }

    if (showWorldEventDialog) {
        var draft by remember(settings.worldEvent) { mutableStateOf(settings.worldEvent) }
        AlertDialog(
            onDismissRequest = { showWorldEventDialog = false },
            containerColor = Palette.Surface,
            titleContentColor = Palette.White,
            textContentColor = Palette.Secondary,
            title = { Text(stringResource(R.string.world_event_title), style = TextStyles.title) },
            text = {
                Field(
                    value = draft,
                    onValueChange = { draft = it },
                    label = stringResource(R.string.world_event_title),
                    placeholder = stringResource(R.string.world_event_placeholder),
                    singleLine = false,
                    minLines = 3,
                    maxLength = 300,
                    supporting = stringResource(R.string.world_event_desc),
                )
            },
            confirmButton = {
                PillButton(stringResource(R.string.save), height = 36.dp, onClick = {
                    showWorldEventDialog = false
                    scope.launch {
                        app.settings.update { s -> s.withBehavior(s.currentBehavior().copy(worldEvent = draft.trim())) }
                    }
                })
            },
            dismissButton = {
                PillButton(stringResource(R.string.clear_action), style = ButtonStyle.TEXT, height = 36.dp, onClick = {
                    showWorldEventDialog = false
                    scope.launch {
                        app.settings.update { s -> s.withBehavior(s.currentBehavior().copy(worldEvent = "")) }
                    }
                })
            },
        )
    }
}

@Composable
private fun WorldEventCard(eventText: String, onEdit: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.Surface)
            .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(12.dp))
            .clickable(onClick = onEdit)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Lucide.Globe, null, tint = Palette.White, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.world_event_title), style = TextStyles.name, modifier = Modifier.weight(1f))
            Icon(Lucide.Pencil, null, tint = Palette.Secondary, modifier = Modifier.size(15.dp))
        }
        Spacer(Modifier.height(6.dp))
        if (eventText.isBlank()) {
            Text(stringResource(R.string.world_event_placeholder), style = TextStyles.bodySecondary)
        } else {
            Text(eventText, style = TextStyles.body)
        }
    }
}

@Composable
private fun ExploreBotRow(bot: BotEntity, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        BotAvatar(bot, 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(bot.name, style = TextStyles.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (bot.verified) {
                    Icon(Lucide.BadgeCheck, null, tint = Palette.White, modifier = Modifier.padding(start = 4.dp).size(15.dp))
                }
                if (bot.muted) {
                    Icon(Lucide.VolumeX, null, tint = Palette.Secondary, modifier = Modifier.padding(start = 6.dp).size(14.dp))
                }
            }
            Text("@${bot.handle}", style = TextStyles.bodySecondary)
            if (bot.bio.isNotBlank()) {
                Text(bot.bio, style = TextStyles.body, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
            if (bot.interests.isNotBlank()) {
                Text(
                    bot.interests.split(',').filter { it.isNotBlank() }.take(4).joinToString(" · ") { "#$it" },
                    style = TextStyles.small.copy(fontWeight = FontWeight.Medium),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}
