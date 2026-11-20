package ai.silksocial.app.ui.chats

import ai.silksocial.app.R
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.ChatMessageEntity
import ai.silksocial.app.data.db.ChatRow
import ai.silksocial.app.data.db.ChatStatus
import ai.silksocial.app.data.repo.MediaStore
import ai.silksocial.app.ui.components.Badge
import ai.silksocial.app.ui.components.BotAvatar
import ai.silksocial.app.ui.components.ButtonStyle
import ai.silksocial.app.ui.components.CenteredMessage
import ai.silksocial.app.ui.components.Divider
import ai.silksocial.app.ui.components.Field
import ai.silksocial.app.ui.components.Format
import ai.silksocial.app.ui.components.GifPickerSheet
import ai.silksocial.app.ui.components.IconAction
import ai.silksocial.app.ui.components.PillButton
import ai.silksocial.app.ui.components.ProfileAvatar
import ai.silksocial.app.ui.components.PulseDots
import ai.silksocial.app.ui.components.UnderlineTabs
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.nav.Routes
import ai.silksocial.app.ui.theme.Inter
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.ArrowUp
import com.composables.icons.lucide.BadgeCheck
import com.composables.icons.lucide.Image
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.Settings
import com.composables.icons.lucide.Trash2
import com.composables.icons.lucide.X
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatsScreen(nav: Nav) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val profile by app.social.activeProfile.collectAsStateWithLifecycle(null)
    val active by remember { app.social.activeChats() }.collectAsStateWithLifecycle(emptyList())
    val requests by remember { app.social.chatRequests() }.collectAsStateWithLifecycle(emptyList())
    val typingChats by app.engine.typingChats.collectAsStateWithLifecycle()

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    var showNewChat by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<ChatRow?>(null) }

    val reqLabel = if (requests.isNotEmpty()) {
        stringResource(R.string.chats_tab_requests_n, requests.size)
    } else {
        stringResource(R.string.chats_tab_requests)
    }

    Column(Modifier.fillMaxSize().background(Palette.Black)) {
        Column(Modifier.statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.clickable { profile?.let { nav.go(Routes.profile(it.id)) } }) { ProfileAvatar(profile, 32.dp) }
                Text(stringResource(R.string.chats_title), style = TextStyles.title, modifier = Modifier.weight(1f).padding(start = 16.dp))
                IconAction(Lucide.Plus, { showNewChat = true })
                IconAction(Lucide.Settings, { nav.go(Routes.SETTINGS) })
            }
            UnderlineTabs(listOf(stringResource(R.string.chats_tab_all), reqLabel), pagerState.currentPage) { idx ->
                scope.launch { pagerState.animateScrollToPage(idx) }
            }
        }

        HorizontalPager(state = pagerState, modifier = Modifier.weight(1f)) { page ->
            val list = if (page == 0) active else requests
            LazyColumn(Modifier.fillMaxSize()) {
                if (list.isEmpty()) {
                    item {
                        CenteredMessage(
                            stringResource(if (page == 0) R.string.chats_empty else R.string.chats_requests_empty),
                            stringResource(if (page == 0) R.string.chats_empty_desc else R.string.chats_requests_empty_desc),
                        )
                    }
                }
                items(list, key = { it.chat.id }) { row ->
                    ChatListRow(
                        row = row,
                        typing = row.chat.id in typingChats,
                        onOpen = { nav.go(Routes.chat(row.chat.id)) },
                        onDelete = { deleteTarget = row },
                    )
                    Divider()
                }
                item { Spacer(Modifier.height(72.dp)) }
            }
        }
    }

    if (showNewChat) {
        NewChatSheet(
            onDismiss = { showNewChat = false },
            onPickBot = { bot ->
                showNewChat = false
                scope.launch {
                    val chatId = app.social.openOrCreateChat(bot.id)
                    nav.go(Routes.chat(chatId))
                }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = Palette.Surface,
            titleContentColor = Palette.White,
            textContentColor = Palette.Secondary,
            title = { Text(stringResource(R.string.delete_chat), style = TextStyles.title) },
            text = { Text(stringResource(R.string.delete_chat_confirm), style = TextStyles.bodySecondary) },
            confirmButton = {
                PillButton(stringResource(R.string.delete_action), height = 36.dp, onClick = {
                    val id = target.chat.id
                    deleteTarget = null
                    scope.launch { app.social.deleteChat(id) }
                })
            },
            dismissButton = {
                PillButton(stringResource(R.string.cancel), style = ButtonStyle.TEXT, height = 36.dp, onClick = { deleteTarget = null })
            },
        )
    }
}

@Composable
private fun ChatListRow(row: ChatRow, typing: Boolean, onOpen: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val bot = row.bot
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BotAvatar(bot, 46.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(bot?.name ?: "@${row.chat.botId}", style = TextStyles.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (bot?.verified == true) Icon(Lucide.BadgeCheck, null, tint = Palette.White, modifier = Modifier.padding(start = 3.dp).size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(Format.relative(context, row.chat.lastMessageAt), style = TextStyles.small)
            }
            Text(
                when {
                    typing -> stringResource(R.string.chat_typing)
                    row.chat.lastMessageText.isNotBlank() -> row.chat.lastMessageText
                    else -> "@${bot?.handle ?: ""}"
                },
                style = if (typing || row.chat.unreadCount > 0) TextStyles.body.copy(fontSize = 14.sp) else TextStyles.bodySecondary.copy(fontSize = 14.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        if (row.chat.unreadCount > 0) {
            Badge(row.chat.unreadCount)
            Spacer(Modifier.width(6.dp))
        }
        IconAction(Lucide.Trash2, onDelete, size = 17.dp, tint = Palette.Secondary)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewChatSheet(onDismiss: () -> Unit, onPickBot: (BotEntity) -> Unit) {
    val app = LocalApp.current
    var query by remember { mutableStateOf("") }
    var followed by remember { mutableStateOf<List<BotEntity>>(emptyList()) }
    val saved by remember { app.social.savedBots() }.collectAsStateWithLifecycle(emptyList())

    LaunchedEffect(Unit) {
        followed = app.social.followedBots()
    }

    val combined = remember(followed, saved, query) {
        val all = (followed + saved).distinctBy { it.id }
        if (query.isBlank()) all else all.filter {
            it.name.contains(query, true) || it.handle.contains(query, true) || it.bio.contains(query, true)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Palette.Surface,
        contentColor = Palette.White,
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            Text(stringResource(R.string.new_chat_title), style = TextStyles.title)
            Spacer(Modifier.height(10.dp))
            Field(query, { query = it }, stringResource(R.string.search), placeholder = stringResource(R.string.new_chat_search))
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(340.dp)) {
                if (combined.isEmpty()) {
                    CenteredMessage(stringResource(R.string.new_chat_empty), stringResource(R.string.new_chat_empty_desc))
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(combined, key = { it.id }) { bot ->
                            Row(
                                Modifier.fillMaxWidth().clickable { onPickBot(bot) }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BotAvatar(bot, 40.dp)
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(bot.name, style = TextStyles.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("@${bot.handle}", style = TextStyles.small, maxLines = 1)
                                }
                            }
                            Divider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChatDetailScreen(nav: Nav, chatId: String) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val chatRow by remember(chatId) { app.social.chatRow(chatId) }.collectAsStateWithLifecycle(null)
    val messages by remember(chatId) { app.social.chatMessages(chatId) }.collectAsStateWithLifecycle(emptyList())
    val typingChats by app.engine.typingChats.collectAsStateWithLifecycle()
    val isTyping = chatId in typingChats

    val listState = rememberLazyListState()
    var inputText by remember { mutableStateOf("") }
    var attachedImage by remember { mutableStateOf<String?>(null) }
    var showGifPicker by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    DisposableEffect(chatId) {
        app.engine.chats.openChatId = chatId
        onDispose {
            if (app.engine.chats.openChatId == chatId) app.engine.chats.openChatId = null
        }
    }

    LaunchedEffect(chatId, messages.size) {
        app.social.markChatRead(chatId)
        val total = messages.size + (if (isTyping) 1 else 0)
        if (total > 0) listState.animateScrollToItem(total - 1)
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = app.media.importImage(uri, 1280)
                if (saved != null) {
                    attachedImage?.let { app.media.delete(it) }
                    attachedImage = saved
                }
            }
        }
    }

    val bot = chatRow?.bot
    val isRequest = chatRow?.chat?.status == ChatStatus.REQUEST

    Column(Modifier.fillMaxSize().background(Palette.Black).navigationBarsPadding().imePadding()) {
        // Top bar
        Column(Modifier.background(Palette.Black).statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(Lucide.ArrowLeft, nav::back)
                Row(
                    Modifier.weight(1f).clickable { bot?.let { nav.go(Routes.bot(it.id)) } }.padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BotAvatar(bot, 34.dp)
                    Column(Modifier.padding(start = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(bot?.name ?: "", style = TextStyles.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (bot?.verified == true) Icon(Lucide.BadgeCheck, null, tint = Palette.White, modifier = Modifier.padding(start = 3.dp).size(14.dp))
                        }
                        Text(
                            if (isTyping) stringResource(R.string.chat_typing) else "@${bot?.handle ?: ""}",
                            style = if (isTyping) TextStyles.small.copy(color = Palette.White) else TextStyles.small,
                            maxLines = 1,
                        )
                    }
                }
                IconAction(Lucide.Trash2, { confirmDelete = true }, size = 19.dp, tint = Palette.Secondary)
            }
            Divider()
        }

        // Messages
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Spacer(Modifier.height(8.dp)) }
            if (messages.isEmpty() && !isTyping) {
                item {
                    CenteredMessage(
                        stringResource(R.string.chat_start_title, bot?.name ?: ""),
                        stringResource(R.string.chat_start_desc),
                    )
                }
            }
            items(messages, key = { it.id }) { msg ->
                MessageBubble(msg = msg, onOpenImage = { nav.go(Routes.image(it)) })
            }
            if (isTyping) {
                item(key = "typing") {
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Start) {
                        Row(
                            Modifier.clip(RoundedCornerShape(16.dp)).background(Palette.Surface)
                                .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(16.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PulseDots()
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }

        Divider()

        // Request banner OR Input bar
        if (isRequest) {
            Column(Modifier.fillMaxWidth().background(Palette.Surface).padding(16.dp)) {
                Text(stringResource(R.string.chat_request_prompt, bot?.handle ?: ""), style = TextStyles.bodySecondary)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(
                        stringResource(R.string.chat_request_delete),
                        style = ButtonStyle.OUTLINED,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            scope.launch {
                                app.social.deleteChat(chatId)
                                nav.back()
                            }
                        },
                    )
                    PillButton(
                        stringResource(R.string.chat_request_accept),
                        style = ButtonStyle.FILLED,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { app.social.acceptChatRequest(chatId) } },
                    )
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().background(Palette.Black)) {
                attachedImage?.let { path ->
                    Box(Modifier.padding(start = 14.dp, top = 10.dp)) {
                        AsyncImage(
                            model = MediaStore.modelFor(path),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(96.dp).clip(RoundedCornerShape(10.dp))
                                .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(10.dp)),
                        )
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(4.dp).size(24.dp).clip(CircleShape)
                                .background(Palette.Black.copy(alpha = 0.8f))
                                .clickable { app.media.delete(path); attachedImage = null },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Lucide.X, null, tint = Palette.White, modifier = Modifier.size(14.dp)) }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconAction(
                        Lucide.Image,
                        { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        size = 20.dp,
                    )
                    Box(
                        Modifier.padding(end = 6.dp).clip(RoundedCornerShape(6.dp))
                            .border(BorderStroke(1.dp, Palette.Outline), RoundedCornerShape(6.dp))
                            .clickable { showGifPicker = true }
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("GIF", fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 11.sp, color = Palette.White)
                    }
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                            .background(Palette.Surface)
                            .border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(20.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        if (inputText.isEmpty()) {
                            Text(stringResource(R.string.chat_input_placeholder), style = TextStyles.body.copy(color = Palette.Tertiary))
                        }
                        BasicTextField(
                            value = inputText,
                            onValueChange = { inputText = it.take(1000) },
                            textStyle = TextStyles.body,
                            maxLines = 4,
                            cursorBrush = SolidColor(Palette.White),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    val canSend = inputText.isNotBlank() || attachedImage != null
                    Box(
                        Modifier.size(38.dp).clip(CircleShape)
                            .background(if (canSend) Palette.White else Palette.Disabled)
                            .clickable(enabled = canSend) {
                                val textToSend = inputText
                                val imgToSend = attachedImage
                                inputText = ""
                                attachedImage = null
                                scope.launch { app.social.sendDirectMessage(chatId, textToSend, imgToSend) }
                            },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Lucide.ArrowUp, null, tint = Palette.Black, modifier = Modifier.size(18.dp)) }
                }
            }
        }
    }

    if (showGifPicker) {
        GifPickerSheet(
            onDismiss = { showGifPicker = false },
            onSelectUrl = { url ->
                attachedImage?.let { app.media.delete(it) }
                attachedImage = url
                showGifPicker = false
            },
            onPickFromGallery = {
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = Palette.Surface,
            titleContentColor = Palette.White,
            textContentColor = Palette.Secondary,
            title = { Text(stringResource(R.string.delete_chat), style = TextStyles.title) },
            text = { Text(stringResource(R.string.delete_chat_confirm), style = TextStyles.bodySecondary) },
            confirmButton = {
                PillButton(stringResource(R.string.delete_action), height = 36.dp, onClick = {
                    confirmDelete = false
                    scope.launch {
                        app.social.deleteChat(chatId)
                        nav.back()
                    }
                })
            },
            dismissButton = {
                PillButton(stringResource(R.string.cancel), style = ButtonStyle.TEXT, height = 36.dp, onClick = { confirmDelete = false })
            },
        )
    }
}

@Composable
private fun MessageBubble(msg: ChatMessageEntity, onOpenImage: (String) -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (msg.fromUser) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            Modifier.widthIn(max = 280.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (msg.fromUser) Palette.White else Palette.Surface)
                .then(
                    if (msg.fromUser) Modifier else Modifier.border(BorderStroke(0.5.dp, Palette.Divider), RoundedCornerShape(16.dp))
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = if (msg.fromUser) Alignment.End else Alignment.Start,
        ) {
            msg.imagePath?.let { path ->
                AsyncImage(
                    model = MediaStore.modelFor(path),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 220.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenImage(path) },
                )
                if (msg.text.isNotBlank()) Spacer(Modifier.height(6.dp))
            }
            if (msg.text.isNotBlank()) {
                Text(
                    msg.text,
                    style = TextStyles.body.copy(color = if (msg.fromUser) Palette.Black else Palette.White),
                )
            }
            Text(
                Format.relative(context, msg.createdAt),
                style = TextStyles.small.copy(
                    fontSize = 11.sp,
                    color = if (msg.fromUser) Palette.Black.copy(alpha = 0.55f) else Palette.Secondary,
                ),
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}
