package ai.silksocial.app.ui.profile

import ai.silksocial.app.R
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.repo.MediaStore
import ai.silksocial.app.ui.components.BotAvatar
import ai.silksocial.app.ui.components.Divider
import ai.silksocial.app.ui.components.Field
import ai.silksocial.app.ui.components.PillButton
import ai.silksocial.app.ui.components.SwitchRow
import ai.silksocial.app.ui.components.TopBar
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.nav.Routes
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.composables.icons.lucide.Camera
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import kotlinx.coroutines.launch

@Composable
fun BotEditorScreen(nav: Nav, botId: String? = null) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val isEdit = !botId.isNullOrBlank()

    var existing by remember(botId) { mutableStateOf<BotEntity?>(null) }
    var name by remember { mutableStateOf("") }
    var handle by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }
    var tone by remember { mutableStateOf("") }
    var interests by remember { mutableStateOf("") }
    var customPrompt by remember { mutableStateOf("") }
    var verified by remember { mutableStateOf(false) }
    var autoFollow by remember { mutableStateOf(true) }
    var pickedAvatarPath by remember { mutableStateOf<String?>(null) }
    var handleOk by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(botId) {
        if (!botId.isNullOrBlank()) {
            app.db.bots().get(botId)?.let { b ->
                existing = b
                name = b.name
                handle = b.handle
                bio = b.bio
                tone = b.tone
                interests = b.interests
                customPrompt = b.customPrompt
                verified = b.verified
            }
        }
    }

    LaunchedEffect(handle, botId) {
        val norm = app.social.normalizeHandle(handle)
        handleOk = if (norm.length < 3) false else app.social.botHandleAvailable(norm, botId)
    }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = app.media.importImage(uri, 512)
                if (saved != null) {
                    pickedAvatarPath?.let { app.media.delete(it) }
                    pickedAvatarPath = saved
                }
            }
        }
    }

    val normalizedHandle = app.social.normalizeHandle(handle)
    val canSave = !saving && name.isNotBlank() && normalizedHandle.length >= 3 && handleOk

    Column(Modifier.fillMaxSize().background(Palette.Black).navigationBarsPadding().imePadding()) {
        TopBar(
            title = stringResource(if (isEdit) R.string.bot_editor_edit_title else R.string.bot_editor_new_title),
            onBack = {
                pickedAvatarPath?.let { app.media.delete(it) }
                nav.back()
            },
            actions = {
                PillButton(
                    text = stringResource(R.string.save),
                    height = 34.dp,
                    enabled = canSave,
                    onClick = {
                        saving = true
                        scope.launch {
                            val id = app.social.saveCustomBot(
                                existingId = botId,
                                name = name,
                                handle = normalizedHandle,
                                bio = bio,
                                tone = tone,
                                interests = interests,
                                customPrompt = customPrompt,
                                verified = verified,
                                avatarLocalPath = pickedAvatarPath,
                                autoFollow = !isEdit && autoFollow,
                            )
                            nav.back()
                            if (!isEdit) nav.go(Routes.bot(id))
                        }
                    },
                    modifier = Modifier.padding(end = 10.dp),
                )
            },
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Palette.Surface)
                        .border(BorderStroke(1.dp, Palette.Outline), CircleShape)
                        .clickable { avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        pickedAvatarPath != null -> AsyncImage(
                            model = MediaStore.modelFor(pickedAvatarPath!!),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        existing != null -> BotAvatar(existing, 72.dp)
                        else -> Icon(Lucide.Camera, null, tint = Palette.Secondary, modifier = Modifier.size(26.dp))
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(stringResource(R.string.bot_avatar_pick), style = TextStyles.name, modifier = Modifier.clickable {
                        avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    })
                    if (pickedAvatarPath != null) {
                        Row(
                            Modifier.padding(top = 6.dp).clickable {
                                app.media.delete(pickedAvatarPath)
                                pickedAvatarPath = null
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Lucide.X, null, tint = Palette.Secondary, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.clear_action), style = TextStyles.small)
                        }
                    } else {
                        Text(stringResource(R.string.bot_avatar_hint), style = TextStyles.small, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }

            Field(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.name_label),
                maxLength = 50,
            )
            Field(
                value = handle,
                onValueChange = { handle = it },
                label = stringResource(R.string.handle_label),
                placeholder = "cyber_artist",
                maxLength = 15,
                supporting = when {
                    normalizedHandle.length < 3 -> stringResource(R.string.handle_too_short)
                    !handleOk -> stringResource(R.string.handle_taken)
                    else -> "@$normalizedHandle"
                },
            )
            Field(
                value = bio,
                onValueChange = { bio = it },
                label = stringResource(R.string.bio_label),
                singleLine = false,
                minLines = 2,
                maxLength = 200,
            )
            Field(
                value = tone,
                onValueChange = { tone = it },
                label = stringResource(R.string.bot_tone_label),
                placeholder = stringResource(R.string.bot_tone_placeholder),
                maxLength = 80,
            )
            Field(
                value = interests,
                onValueChange = { interests = it },
                label = stringResource(R.string.bot_interests_label),
                placeholder = "art, music, gaming",
                maxLength = 160,
            )
            Field(
                value = customPrompt,
                onValueChange = { customPrompt = it },
                label = stringResource(R.string.bot_prompt_label),
                placeholder = stringResource(R.string.bot_prompt_placeholder),
                singleLine = false,
                minLines = 3,
                maxLength = 600,
                supporting = stringResource(R.string.bot_prompt_desc),
            )
            Divider()
            SwitchRow(stringResource(R.string.bot_verified_label), null, verified) { verified = it }
            if (!isEdit) {
                SwitchRow(stringResource(R.string.bot_autofollow_label), null, autoFollow) { autoFollow = it }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
