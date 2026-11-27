package ai.silksocial.app.ui.home

import ai.silksocial.app.R
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.PostEntity
import ai.silksocial.app.data.db.PostRow
import ai.silksocial.app.ui.chats.ChatsScreen
import ai.silksocial.app.ui.components.Badge
import ai.silksocial.app.ui.components.CenteredMessage
import ai.silksocial.app.ui.components.Divider
import ai.silksocial.app.ui.components.ForwardPostSheet
import ai.silksocial.app.ui.components.IconAction
import ai.silksocial.app.ui.components.LoadingRow
import ai.silksocial.app.ui.components.PostActions
import ai.silksocial.app.ui.components.PostCard
import ai.silksocial.app.ui.components.ProfileAvatar
import ai.silksocial.app.ui.components.UnderlineTabs
import ai.silksocial.app.ui.explore.ExploreScreen
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.nav.Routes
import ai.silksocial.app.ui.notifications.NotificationsScreen
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.Bell
import com.composables.icons.lucide.House
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Mail
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.Search
import com.composables.icons.lucide.Settings
import com.composables.icons.lucide.X
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Builds the standard post actions bound to navigation and the repository, including Forward-to-DM modal sheet. */
@Composable
fun rememberPostActions(nav: Nav): PostActions {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val activeId by app.social.activeProfileId.collectAsStateWithLifecycle(app.settings.current.activeProfileId)
    var forwardingPost by remember { mutableStateOf<PostEntity?>(null) }

    forwardingPost?.let { post ->
        ForwardPostSheet(
            post = post,
            onDismiss = { forwardingPost = null },
            onSent = { forwardingPost = null },
        )
    }

    return remember(nav, activeId) {
        PostActions(
            open = { nav.go(Routes.post(it.id)) },
            openBot = { nav.go(Routes.bot(it)) },
            openUser = { nav.go(Routes.profile(it)) },
            like = { scope.launch { app.social.toggleLike(it) } },
            repost = { scope.launch { app.social.toggleRepost(it) } },
            reply = { nav.go(Routes.compose(it.id)) },
            vote = { post, poll, i -> scope.launch { app.social.vote(post, poll, i) } },
            openImage = { nav.go(Routes.image(it)) },
            activeProfileId = activeId,
            edit = { nav.go(Routes.compose(editId = it.id)) },
            delete = { scope.launch { app.social.deletePost(it.id) } },
            quote = { nav.go(Routes.compose(quoteId = it.id)) },
            bookmark = { scope.launch { app.social.toggleBookmark(it) } },
            forwardToDm = { forwardingPost = it },
            notInterested = { scope.launch { app.social.markNotInterested(it) } },
            muteBot = { scope.launch { app.social.toggleMuteBot(it) } },
            onHashtag = { tag -> nav.go(Routes.explore("#$tag")) },
            onMention = { handle ->
                scope.launch {
                    val bot = app.social.botByHandle(handle)
                    if (bot != null) {
                        nav.go(Routes.bot(bot.id))
                    } else {
                        val user = app.social.profileByHandle(handle)
                        if (user != null) nav.go(Routes.profile(user.id))
                        else nav.go(Routes.explore("@$handle"))
                    }
                }
            },
        )
    }
}

@Composable
fun MainScreen(nav: Nav, openTarget: MutableState<String?>) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(0) }
    var feedTab by rememberSaveable { mutableStateOf(0) }
    val forYouState = rememberLazyListState()
    val followingState = rememberLazyListState()
    val unread by app.social.unreadCount().collectAsStateWithLifecycle(0)
    val chatBadge by app.social.chatBadgeCount().collectAsStateWithLifecycle(0)
    val actions = rememberPostActions(nav)

    LaunchedEffect(openTarget.value) {
        when (openTarget.value) {
            "notifications" -> { tab = 3; openTarget.value = null }
            "chats" -> { tab = 2; openTarget.value = null }
            "explore" -> { tab = 1; openTarget.value = null }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = tab,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(220)) { dir * it / 6 } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(180)) { -dir * it / 6 } + fadeOut(tween(150)))
                },
                label = "mainTab",
            ) { currentTab ->
                when (currentTab) {
                    0 -> HomeFeed(
                        nav = nav,
                        feedTab = feedTab,
                        onFeedTabChange = { feedTab = it },
                        forYouState = forYouState,
                        followingState = followingState,
                        actions = actions,
                    )
                    1 -> ExploreScreen(nav, actions = actions, showBack = false)
                    2 -> ChatsScreen(nav)
                    else -> NotificationsScreen(nav)
                }
            }
            Divider()
            Row(Modifier.fillMaxWidth().background(Palette.Black).navigationBarsPadding().height(54.dp)) {
                listOf(
                    Lucide.House to 0,
                    Lucide.Search to 1,
                    Lucide.Mail to 2,
                    Lucide.Bell to 3,
                ).forEach { (icon, i) ->
                    Box(Modifier.weight(1f).height(54.dp).clickable {
                        if (i == 0 && tab == 0) {
                            scope.launch { (if (feedTab == 0) forYouState else followingState).animateScrollToItem(0) }
                        }
                        tab = i
                    }, contentAlignment = Alignment.Center) {
                        Icon(icon, null, tint = if (tab == i) Palette.White else Palette.Tertiary, modifier = Modifier.size(24.dp))
                        if (i == 2 && chatBadge > 0) Box(Modifier.offset(x = 12.dp, y = (-10).dp)) { Badge(chatBadge) }
                        if (i == 3 && unread > 0) Box(Modifier.offset(x = 12.dp, y = (-10).dp)) { Badge(unread) }
                    }
                }
            }
        }
        if (tab == 0) {
            Box(
                Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 18.dp, bottom = 74.dp)
                    .size(56.dp).clip(CircleShape).background(Palette.White).clickable { nav.go(Routes.compose()) },
                contentAlignment = Alignment.Center,
            ) { Icon(Lucide.Plus, null, tint = Palette.Black, modifier = Modifier.size(26.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeFeed(
    nav: Nav,
    feedTab: Int,
    onFeedTabChange: (Int) -> Unit,
    forYouState: LazyListState,
    followingState: LazyListState,
    actions: PostActions,
) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val profile by app.social.activeProfile.collectAsStateWithLifecycle()
    val forYou by app.social.forYouState.collectAsStateWithLifecycle()
    val following by app.social.followingState.collectAsStateWithLifecycle()
    val loading by app.engine.feedLoading.collectAsStateWithLifecycle()
    val refreshing by app.engine.refreshing.collectAsStateWithLifecycle()
    val error by app.engine.lastError.collectAsStateWithLifecycle()
    var wasRefreshing by remember { mutableStateOf(false) }

    val pagerState = rememberPagerState(initialPage = feedTab, pageCount = { 2 })
    LaunchedEffect(pagerState.currentPage) {
        if (feedTab != pagerState.currentPage) onFeedTabChange(pagerState.currentPage)
    }

    LaunchedEffect(refreshing) {
        if (wasRefreshing && !refreshing) {
            (if (pagerState.currentPage == 0) forYouState else followingState).animateScrollToItem(0)
        }
        wasRefreshing = refreshing
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.background(Palette.Black).statusBarsPadding()) {
            Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp)) {
                Box(Modifier.align(Alignment.CenterStart).clickable { profile?.let { nav.go(Routes.profile(it.id)) } }) {
                    ProfileAvatar(profile, 32.dp)
                }
                Icon(
                    painterResource(R.drawable.ic_stat_mark), null, tint = Palette.White,
                    modifier = Modifier.align(Alignment.Center).size(28.dp),
                )
                Box(Modifier.align(Alignment.CenterEnd)) { IconAction(Lucide.Settings, { nav.go(Routes.SETTINGS) }) }
            }
            UnderlineTabs(listOf(stringResource(R.string.for_you), stringResource(R.string.following)), pagerState.currentPage) { i ->
                if (i == pagerState.currentPage) {
                    scope.launch { (if (i == 0) forYouState else followingState).animateScrollToItem(0) }
                } else {
                    scope.launch { pagerState.animateScrollToPage(i) }
                }
                onFeedTabChange(i)
            }
        }
        if (error != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ai_error, error ?: ""), style = TextStyles.small, maxLines = 3, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.retry), style = TextStyles.label, modifier = Modifier.padding(start = 12.dp).clickable {
                    app.engine.retryNow()
                })
                IconAction(Lucide.X, { app.engine.clearError() }, size = 16.dp, tint = Palette.Secondary)
            }
            Divider()
        }
        val pullState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                if (pagerState.currentPage == 0) app.engine.refreshForYou() else app.engine.refreshFollowing()
            },
            state = pullState,
            modifier = Modifier.weight(1f),
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullState, isRefreshing = refreshing, modifier = Modifier.align(Alignment.TopCenter),
                    containerColor = Palette.Elevated, color = Palette.White,
                )
            },
        ) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                if (page == 0) {
                    FeedList(forYou, forYouState, actions, loading && !refreshing, emptyTitle = stringResource(R.string.feed_generating), emptyBody = null) {
                        app.engine.requestFeedPage()
                    }
                } else {
                    FeedList(
                        following, followingState, actions, false,
                        emptyTitle = stringResource(R.string.following_empty), emptyBody = stringResource(R.string.following_empty_desc),
                    ) {}
                }
            }
        }
    }
}

@Composable
private fun LocalAppContextQuantity(id: Int, n: Int): String =
    androidx.compose.ui.platform.LocalContext.current.resources.getQuantityString(id, n, n)

@Composable
fun FeedList(
    rows: List<PostRow>,
    state: LazyListState,
    actions: PostActions,
    loading: Boolean,
    emptyTitle: String,
    emptyBody: String?,
    onNearEnd: () -> Unit,
) {
    val app = LocalApp.current
    LaunchedEffect(state, rows.size) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (rows.isNotEmpty() && rows.size - last <= 8) onNearEnd() }
    }
    LaunchedEffect(state, rows) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String } }
            .distinctUntilChanged()
            .collect { keys -> app.social.markSeen(keys) }
    }
    LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
        if (rows.isEmpty()) {
            item {
                if (loading || emptyBody == null) LoadingRow(emptyTitle) else CenteredMessage(emptyTitle, emptyBody)
            }
        }
        items(rows, key = { it.post.id }) { row ->
            PostCard(row, actions)
        }
        if (rows.isNotEmpty() && loading) item { LoadingRow(stringResource(R.string.loading_more)) }
        item { Box(Modifier.height(96.dp)) }
    }
}

fun PostRow.isUser() = post.authorKind == AuthorKind.USER
