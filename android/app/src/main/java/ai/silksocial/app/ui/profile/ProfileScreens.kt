package ai.silksocial.app.ui.profile

import ai.silksocial.app.R
import ai.silksocial.app.data.db.AvatarKind
import ai.silksocial.app.data.db.Persistence
import ai.silksocial.app.data.db.UserProfileEntity
import ai.silksocial.app.ui.components.BotAvatar
import ai.silksocial.app.ui.components.ButtonStyle
import ai.silksocial.app.ui.components.CenteredMessage
import ai.silksocial.app.ui.components.Divider
import ai.silksocial.app.ui.components.Field
import ai.silksocial.app.ui.components.Format
import ai.silksocial.app.ui.components.GeneratedAvatar
import ai.silksocial.app.ui.components.IconAction
import ai.silksocial.app.ui.components.PillButton
import ai.silksocial.app.ui.components.PostCard
import ai.silksocial.app.ui.components.ProfileAvatar
import ai.silksocial.app.ui.components.TopBar
import ai.silksocial.app.ui.components.UnderlineTabs
import ai.silksocial.app.ui.home.rememberPostActions
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.nav.Routes
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.BadgeCheck
import com.composables.icons.lucide.Calendar
import com.composables.icons.lucide.Camera
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.ChevronDown
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Mail
import com.composables.icons.lucide.MapPin
import com.composables.icons.lucide.Pencil
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.Trash2
import com.composables.icons.lucide.UserPlus
import com.composables.icons.lucide.Users
import com.composables.icons.lucide.Volume2
import com.composables.icons.lucide.VolumeX
import com.composables.icons.lucide.X
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.absoluteValue
import kotlin.random.Random

@Composable
private fun GeneratedBanner(seed: Long, modifier: Modifier = Modifier) {
    Canvas(modifier.background(Palette.Surface)) {
        val r = Random(seed)
        val count = 10
        repeat(count) {
            val x1 = r.nextFloat() * size.width
            val y1 = r.nextFloat() * size.height
            val x2 = r.nextFloat() * size.width
            val y2 = r.nextFloat() * size.height
            val v = 24 + (r.nextInt(32))
            drawLine(Color(v, v, v), Offset(x1, y1), Offset(x2, y2), strokeWidth = 1.5f)
        }
        repeat(4) {
            val cx = r.nextFloat() * size.width
            val cy = r.nextFloat() * size.height
            val rad = 18f + r.nextFloat() * 70f
            val v = 22 + r.nextInt(26)
            drawCircle(Color(v, v, v), radius = rad, center = Offset(cx, cy), style = androidx.compose.ui.graphics.drawscope.Stroke(1.2f))
        }
    }
}

@Composable
private fun OverlayCircleButton(icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(34.dp).clip(CircleShape).background(Palette.Black.copy(alpha = 0.7f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = Palette.White, modifier = Modifier.size(18.dp)) }
}

@Composable
private fun FollowCounts(following: Int, followers: Int) {
    val context = LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Format.compact(context, following), style = TextStyles.body.copy(fontWeight = FontWeight.Bold, fontSize = 14.sp))
            Text(" " + stringResource(R.string.following_count_label), style = TextStyles.small.copy(fontSize = 14.sp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Format.compact(context, followers), style = TextStyles.body.copy(fontWeight = FontWeight.Bold, fontSize = 14.sp))
            Text(" " + stringResource(R.string.followers_count_label), style = TextStyles.small.copy(fontSize = 14.sp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(nav: Nav, profileId: Long) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activeId by app.social.activeProfileId.collectAsStateWithLifecycle(app.settings.current.activeProfileId)
    val targetId = if (profileId > 0) profileId else activeId
    val profile by remember(targetId) { app.db.profiles().observe(targetId) }.collectAsStateWithLifecycle(null)
    val allProfiles by app.social.profiles.collectAsStateWithLifecycle(emptyList())
    val posts by remember(targetId) { app.social.userPosts(targetId) }.collectAsStateWithLifecycle(emptyList())
    val replies by remember(targetId) { app.social.userReplies(targetId) }.collectAsStateWithLifecycle(emptyList())
    val likes by remember(targetId) { app.social.userLikes(targetId) }.collectAsStateWithLifecycle(emptyList())
    val bookmarks by remember(targetId) { app.social.userBookmarks(targetId) }.collectAsStateWithLifecycle(emptyList())
    val actions = rememberPostActions(nav)
    var tab by rememberSaveable { mutableStateOf(0) }
    var showSwitcher by remember { mutableStateOf(false) }
    var showGenAvatar by remember { mutableStateOf(false) }
    var deleteAccountTarget by remember { mutableStateOf<UserProfileEntity?>(null) }

    val isActive = profile?.id == activeId

    Box(
        Modifier.fillMaxSize().background(Palette.Black).pointerInput(tab) {
            var totalDrag = 0f
            detectHorizontalDragGestures(
                onDragStart = { totalDrag = 0f },
                onDragEnd = {
                    if (totalDrag < -90f && tab < 3) tab++
                    else if (totalDrag > 90f && tab > 0) tab--
                },
                onHorizontalDrag = { _, dragAmount -> totalDrag += dragAmount },
            )
        }
    ) {
        LazyColumn(Modifier.fillMaxSize().navigationBarsPadding()) {
            item {
                val p = profile
                Box(Modifier.fillMaxWidth()) {
                    Box(Modifier.fillMaxWidth().height(145.dp).background(Palette.Surface)) {
                        if (p?.bannerPath != null) {
                            AsyncImage(
                                model = File(p.bannerPath), contentDescription = null,
                                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                            )
                        } else if (p != null) {
                            GeneratedBanner(p.handle.hashCode().toLong() * 17, Modifier.fillMaxSize())
                        }
                        Row(
                            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            OverlayCircleButton(Lucide.ArrowLeft, nav::back)
                            OverlayCircleButton(Lucide.Users, { showSwitcher = true })
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 108.dp, start = 16.dp, end = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Box(
                            Modifier.size(78.dp).clip(CircleShape).background(Palette.Black)
                                .border(BorderStroke(3.dp, Palette.Black), CircleShape)
                                .clickable(enabled = p != null) {
                                    val av = p?.avatarPath?.takeIf { it.isNotBlank() }
                                    if (av != null) nav.go(Routes.image(av))
                                    else if (p != null) showGenAvatar = true
                                },
                            contentAlignment = Alignment.Center,
                        ) { ProfileAvatar(p, 72.dp) }
                        if (p != null) {
                            if (isActive) {
                                PillButton(
                                    stringResource(R.string.edit_profile),
                                    style = ButtonStyle.OUTLINED,
                                    height = 36.dp,
                                    onClick = { nav.go(Routes.profileEdit(p.id)) },
                                )
                            } else {
                                PillButton(
                                    stringResource(R.string.switch_to_profile),
                                    style = ButtonStyle.FILLED,
                                    height = 36.dp,
                                    onClick = { scope.launch { app.social.switchProfile(p.id) } },
                                )
                            }
                        }
                    }
                }
                if (p != null) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(p.name, style = TextStyles.title)
                        Row(
                            Modifier.clickable { showSwitcher = true }.padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("@${p.handle}", style = TextStyles.bodySecondary)
                            Icon(Lucide.ChevronDown, null, tint = Palette.Secondary, modifier = Modifier.padding(start = 4.dp).size(15.dp))
                        }
                        if (p.bio.isNotBlank()) {
                            Text(p.bio, style = TextStyles.body, modifier = Modifier.padding(top = 10.dp))
                        }
                        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Lucide.Calendar, null, tint = Palette.Secondary, modifier = Modifier.size(14.dp))
                            Text(
                                stringResource(R.string.joined_date, Format.joined(context, p.createdAt)),
                                style = TextStyles.small, modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        FollowCounts(p.following, p.followers)
                    }
                }
                UnderlineTabs(
                    listOf(
                        stringResource(R.string.tab_posts),
                        stringResource(R.string.tab_replies),
                        stringResource(R.string.tab_likes),
                        stringResource(R.string.tab_bookmarks),
                    ),
                    tab, { tab = it },
                )
            }
            item {
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = {
                        val dir = if (targetState > initialState) 1 else -1
                        (slideInHorizontally(tween(200)) { dir * it / 5 } + fadeIn(tween(180))) togetherWith
                            (slideOutHorizontally(tween(160)) { -dir * it / 5 } + fadeOut(tween(140)))
                    },
                    label = "profileTab",
                ) { currentTab ->
                    val list = when (currentTab) {
                        0 -> posts
                        1 -> replies
                        2 -> likes
                        else -> bookmarks
                    }
                    Column(Modifier.fillMaxWidth()) {
                        if (list.isEmpty()) {
                            CenteredMessage(
                                stringResource(
                                    when (currentTab) {
                                        0 -> R.string.no_posts_yet
                                        1 -> R.string.no_replies_yet
                                        2 -> R.string.no_likes_yet
                                        else -> R.string.no_bookmarks_yet
                                    }
                                ),
                            )
                        } else {
                            list.forEach { row -> PostCard(row, actions) }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(96.dp)) }
        }

        // Floating "+" compose button in bottom right of profile screen.
        if (isActive) {
            Box(
                Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(18.dp)
                    .size(56.dp).clip(CircleShape).background(Palette.White).clickable { nav.go(Routes.compose()) },
                contentAlignment = Alignment.Center,
            ) { Icon(Lucide.Plus, null, tint = Palette.Black, modifier = Modifier.size(26.dp)) }
        }
        if (showGenAvatar && profile != null) {
            val p = profile!!
            GeneratedAvatarDialog(
                seed = p.handle.hashCode().toLong() * 31,
                name = p.name,
                initials = true,
                onDismiss = { showGenAvatar = false },
            )
        }
    }

    if (showSwitcher) {
        ModalBottomSheet(
            onDismissRequest = { showSwitcher = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Palette.Surface,
            contentColor = Palette.White,
            dragHandle = null,
        ) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 16.dp)) {
                Text(stringResource(R.string.accounts_title), style = TextStyles.title, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                Divider()
                allProfiles.forEach { acc ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            showSwitcher = false
                            scope.launch {
                                app.social.switchProfile(acc.id)
                                if (acc.id != targetId) {
                                    nav.back()
                                    nav.go(Routes.profile(acc.id))
                                }
                            }
                        }.padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProfileAvatar(acc, 40.dp)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(acc.name, style = TextStyles.name)
                            Text("@${acc.handle}", style = TextStyles.small)
                        }
                        if (acc.id == activeId) Icon(Lucide.Check, null, tint = Palette.White, modifier = Modifier.size(18.dp))
                        IconAction(
                            Lucide.Trash2,
                            { deleteAccountTarget = acc },
                            size = 17.dp,
                            tint = Palette.Secondary,
                        )
                    }
                }
                Divider()
                Row(
                    Modifier.fillMaxWidth().clickable {
                        showSwitcher = false
                        nav.go(Routes.profileNew(first = false))
                    }.padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Lucide.UserPlus, null, tint = Palette.White, modifier = Modifier.size(20.dp))
                    Text(stringResource(R.string.create_another_profile), style = TextStyles.label, modifier = Modifier.padding(start = 14.dp))
                }
            }
        }
    }

    deleteAccountTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteAccountTarget = null },
            containerColor = Palette.Surface,
            titleContentColor = Palette.White,
            textContentColor = Palette.Secondary,
            title = { Text(stringResource(R.string.delete_account_title), style = TextStyles.title) },
            text = { Text(stringResource(R.string.delete_account_confirm, target.handle), style = TextStyles.bodySecondary) },
            confirmButton = {
                PillButton(stringResource(R.string.delete_action), height = 36.dp, onClick = {
                    deleteAccountTarget = null
                    showSwitcher = false
                    scope.launch {
                        val nextId = app.social.deleteProfile(target.id)
                        if (nextId != null) {
                            nav.goClear(Routes.MAIN)
                        } else {
                            nav.goClear(Routes.profileNew(first = true))
                        }
                    }
                })
            },
            dismissButton = {
                PillButton(stringResource(R.string.cancel), style = ButtonStyle.TEXT, height = 36.dp, onClick = { deleteAccountTarget = null })
            },
        )
    }
}

@Composable
fun EditProfileScreen(nav: Nav, profileId: Long) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val loaded by remember(profileId) { app.db.profiles().observe(profileId) }.collectAsStateWithLifecycle(null)
    var initialized by remember(profileId) { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var handle by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }
    var avatarPath by remember { mutableStateOf<String?>(null) }
    var bannerPath by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(loaded?.id) {
        val p = loaded ?: return@LaunchedEffect
        if (!initialized) {
            name = p.name
            handle = p.handle
            bio = p.bio
            avatarPath = p.avatarPath
            bannerPath = p.bannerPath
            initialized = true
        }
    }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { avatarPath = app.media.importImage(uri, 800) ?: avatarPath }
    }
    val bannerPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { bannerPath = app.media.importImage(uri, 1400) ?: bannerPath }
    }

    Column(Modifier.fillMaxSize().background(Palette.Black).navigationBarsPadding().imePadding()) {
        TopBar(
            stringResource(R.string.edit_profile),
            onBack = nav::back,
            actions = {
                PillButton(
                    stringResource(R.string.save),
                    height = 34.dp,
                    enabled = loaded != null && name.isNotBlank() && handle.length >= 3 && !saving,
                    onClick = {
                        val p = loaded ?: return@PillButton
                        saving = true; error = null
                        scope.launch {
                            if (!app.social.handleAvailable(handle, exceptProfile = p.id)) {
                                error = app.getString(R.string.handle_taken)
                                saving = false
                                return@launch
                            }
                            app.social.updateProfile(p.copy(name = name, handle = handle, bio = bio, avatarPath = avatarPath, bannerPath = bannerPath))
                            nav.back()
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
            },
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth()) {
                Box(
                    Modifier.fillMaxWidth().height(130.dp).background(Palette.Surface)
                        .clickable { bannerPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (bannerPath != null) {
                        AsyncImage(model = File(bannerPath!!), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    Box(Modifier.size(40.dp).clip(CircleShape).background(Palette.Black.copy(alpha = 0.65f)), contentAlignment = Alignment.Center) {
                        Icon(Lucide.Camera, null, tint = Palette.White, modifier = Modifier.size(20.dp))
                    }
                }
                Box(
                    Modifier.padding(top = 92.dp, start = 16.dp).size(78.dp).clip(CircleShape)
                        .background(Palette.Black).border(BorderStroke(3.dp, Palette.Black), CircleShape)
                        .clickable { avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    contentAlignment = Alignment.Center,
                ) {
                    ProfileAvatar(UserProfileEntity(handle = handle.ifBlank { "me" }, name = name, avatarPath = avatarPath), 72.dp)
                    Box(Modifier.size(32.dp).clip(CircleShape).background(Palette.Black.copy(alpha = 0.65f)), contentAlignment = Alignment.Center) {
                        Icon(Lucide.Camera, null, tint = Palette.White, modifier = Modifier.size(16.dp))
                    }
                }
            }
            Column(Modifier.padding(16.dp)) {
                Field(name, { name = it }, stringResource(R.string.name), maxLength = 50)
                Spacer(Modifier.height(12.dp))
                Field(handle, { handle = app.social.normalizeHandle(it) }, stringResource(R.string.handle), maxLength = 15)
                Spacer(Modifier.height(12.dp))
                Field(bio, { bio = it }, stringResource(R.string.bio), singleLine = false, minLines = 3, maxLength = 160,
                    supporting = stringResource(R.string.bio_hint))
                error?.let { Text(it, style = TextStyles.small.copy(color = Palette.White), modifier = Modifier.padding(top = 12.dp)) }
            }
        }
    }
}

@Composable
fun BotProfileScreen(nav: Nav, botId: String) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val bot by remember(botId) { app.social.bot(botId) }.collectAsStateWithLifecycle(null)
    val following by remember(botId) { app.social.isFollowing(botId) }.collectAsStateWithLifecycle(false)
    val followsYou by remember(botId) { app.social.followsYou(botId) }.collectAsStateWithLifecycle(false)
    val posts by remember(botId) { app.social.botPosts(botId) }.collectAsStateWithLifecycle(emptyList())
    val replies by remember(botId) { app.social.botReplies(botId) }.collectAsStateWithLifecycle(emptyList())
    val actions = rememberPostActions(nav)
    var tab by rememberSaveable { mutableStateOf(0) }
    var showGenAvatar by remember { mutableStateOf(false) }

    LaunchedEffect(bot?.id) {
        val b = bot
        if (b != null && b.bio.isBlank()) {
            app.engine.onBotProfileOpened(b.id)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().background(Palette.Black).navigationBarsPadding().pointerInput(tab) {
            var totalDrag = 0f
            detectHorizontalDragGestures(
                onDragStart = { totalDrag = 0f },
                onDragEnd = {
                    if (totalDrag < -90f && tab < 1) tab = 1
                    else if (totalDrag > 90f && tab > 0) tab = 0
                },
                onHorizontalDrag = { _, dragAmount -> totalDrag += dragAmount },
            )
        }
    ) {
        item {
            val b = bot
            Box(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(145.dp)) {
                    GeneratedBanner(b?.bannerSeed ?: botId.hashCode().toLong(), Modifier.fillMaxSize())
                    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp)) {
                        OverlayCircleButton(Lucide.ArrowLeft, nav::back)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 108.dp, start = 16.dp, end = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Box(
                        Modifier.size(78.dp).clip(CircleShape).background(Palette.Black)
                            .border(BorderStroke(3.dp, Palette.Black), CircleShape)
                            .clickable(enabled = b != null) {
                                val src = b?.avatarLocal?.takeIf { File(it).exists() }
                                    ?: b?.avatarUrl?.takeIf { it.isNotBlank() }
                                if (src != null) nav.go(Routes.image(src))
                                else if (b != null) showGenAvatar = true
                            },
                        contentAlignment = Alignment.Center,
                    ) { BotAvatar(b, 72.dp) }
                    if (b != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(36.dp).clip(CircleShape)
                                    .border(BorderStroke(1.dp, Palette.Outline), CircleShape)
                                    .clickable { nav.go(Routes.botEditor(b.id)) },
                                contentAlignment = Alignment.Center,
                            ) { Icon(Lucide.Pencil, null, tint = Palette.White, modifier = Modifier.size(16.dp)) }
                            Box(
                                Modifier.size(36.dp).clip(CircleShape)
                                    .background(if (b.muted) Palette.White else Color.Transparent)
                                    .border(BorderStroke(1.dp, if (b.muted) Palette.White else Palette.Outline), CircleShape)
                                    .clickable { scope.launch { app.social.toggleMuteBot(b.id) } },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    if (b.muted) Lucide.Volume2 else Lucide.VolumeX,
                                    null,
                                    tint = if (b.muted) Palette.Black else Palette.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Box(
                                Modifier.size(36.dp).clip(CircleShape)
                                    .border(BorderStroke(1.dp, Palette.Outline), CircleShape)
                                    .clickable {
                                        scope.launch {
                                            val chatId = app.social.openOrCreateChat(b.id)
                                            nav.go(Routes.chat(chatId))
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) { Icon(Lucide.Mail, null, tint = Palette.White, modifier = Modifier.size(17.dp)) }
                            PillButton(
                                stringResource(if (following) R.string.following_btn else R.string.follow_btn),
                                style = if (following) ButtonStyle.OUTLINED else ButtonStyle.FILLED,
                                height = 36.dp,
                                onClick = { scope.launch { app.social.toggleFollow(b.id) } },
                            )
                        }
                    }
                }
            }
            if (b != null) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(b.name, style = TextStyles.title)
                        if (b.verified) Icon(Lucide.BadgeCheck, null, tint = Palette.White, modifier = Modifier.padding(start = 5.dp).size(18.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                        Text("@${b.handle}", style = TextStyles.bodySecondary)
                        if (followsYou) {
                            Text(
                                stringResource(R.string.follows_you),
                                style = TextStyles.small.copy(color = Palette.White, fontSize = 11.sp),
                                modifier = Modifier.padding(start = 8.dp)
                                    .border(BorderStroke(0.5.dp, Palette.Outline), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (b.muted) {
                            Text(
                                stringResource(R.string.bot_muted_badge),
                                style = TextStyles.small.copy(color = Palette.White, fontSize = 11.sp),
                                modifier = Modifier.padding(start = 8.dp)
                                    .border(BorderStroke(0.5.dp, Palette.Outline), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (b.bio.isNotBlank()) {
                        Text(b.bio, style = TextStyles.body, modifier = Modifier.padding(top = 10.dp))
                    }
                    Row(
                        Modifier.padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (b.location.isNotBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Lucide.MapPin, null, tint = Palette.Secondary, modifier = Modifier.size(14.dp))
                                Text(b.location, style = TextStyles.small, modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Lucide.Calendar, null, tint = Palette.Secondary, modifier = Modifier.size(14.dp))
                            Text(
                                stringResource(R.string.joined_date, Format.joined(context, b.createdAt)),
                                style = TextStyles.small, modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    FollowCounts(b.following, b.followers)
                    if (b.persistence == Persistence.SAVED && !following) {
                        Text(
                            stringResource(R.string.bot_saved_forget),
                            style = TextStyles.small,
                            modifier = Modifier.padding(top = 10.dp).clickable { scope.launch { app.social.forgetBot(b.id) } },
                        )
                    }
                }
            }
            UnderlineTabs(listOf(stringResource(R.string.tab_posts), stringResource(R.string.tab_replies)), tab, { tab = it })
        }
        item {
            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(200)) { dir * it / 5 } + fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(160)) { -dir * it / 5 } + fadeOut(tween(140)))
                },
                label = "botTab",
            ) { currentTab ->
                val list = if (currentTab == 0) posts else replies
                Column(Modifier.fillMaxWidth()) {
                    if (list.isEmpty()) {
                        CenteredMessage(stringResource(if (currentTab == 0) R.string.no_posts_yet else R.string.no_replies_yet))
                    } else {
                        list.forEach { row -> PostCard(row, actions) }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(48.dp)) }
    }
    if (showGenAvatar && bot != null) {
        val b = bot!!
        GeneratedAvatarDialog(
            seed = b.avatarSeed,
            name = b.name,
            initials = b.avatarKind == AvatarKind.INITIALS,
            onDismiss = { showGenAvatar = false },
        )
    }
}

@Composable
private fun GeneratedAvatarDialog(seed: Long, name: String, initials: Boolean, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier.fillMaxSize().background(Palette.Black).clickable(onClick = onDismiss),
        ) {
            GeneratedAvatar(seed, name, initials, 260.dp, Modifier.align(Alignment.Center))
            Box(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(8.dp)) {
                IconAction(Lucide.X, onDismiss)
            }
        }
    }
}
