package ai.silksocial.app.ui.onboarding

import ai.silksocial.app.R
import ai.silksocial.app.data.db.UserProfileEntity
import ai.silksocial.app.sim.SimulationEngine
import ai.silksocial.app.ui.components.ButtonStyle
import ai.silksocial.app.ui.components.Field
import ai.silksocial.app.ui.components.PillButton
import ai.silksocial.app.ui.components.ProfileAvatar
import ai.silksocial.app.ui.components.PulseDots
import ai.silksocial.app.ui.components.TopBar
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.nav.Routes
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun CreateProfileScreen(nav: Nav, first: Boolean) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var handle by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }
    var avatar by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { avatar = app.media.importImage(uri, 800) }
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        if (first) {
            Column(Modifier.statusBarsPadding().padding(start = 24.dp, end = 24.dp, top = 32.dp)) {
                Text(stringResource(R.string.create_profile_title), style = TextStyles.headline)
                Text(stringResource(R.string.create_profile_desc), style = TextStyles.bodySecondary, modifier = Modifier.padding(top = 8.dp))
            }
        } else {
            TopBar(stringResource(R.string.new_profile), onBack = nav::back)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.clickable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    ProfileAvatar(UserProfileEntity(handle = handle.ifBlank { "me" }, name = name, avatarPath = avatar), 72.dp)
                }
                Text(
                    stringResource(R.string.choose_avatar), style = TextStyles.label,
                    modifier = Modifier.padding(start = 16.dp).clickable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                )
            }
            Spacer(Modifier.height(20.dp))
            Field(name, { name = it }, stringResource(R.string.name), maxLength = 50)
            Spacer(Modifier.height(12.dp))
            Field(handle, { handle = app.social.normalizeHandle(it) }, stringResource(R.string.handle), placeholder = "username", maxLength = 15,
                supporting = stringResource(R.string.handle_hint))
            Spacer(Modifier.height(12.dp))
            Field(bio, { bio = it }, stringResource(R.string.bio), singleLine = false, minLines = 3, maxLength = 160,
                supporting = stringResource(R.string.bio_hint))
            error?.let { Text(it, style = TextStyles.small.copy(color = Palette.White), modifier = Modifier.padding(top = 12.dp)) }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
            PillButton(stringResource(R.string.create), enabled = name.isNotBlank() && handle.length >= 3 && !busy, onClick = {
                busy = true
                scope.launch {
                    if (!app.social.handleAvailable(handle)) {
                        error = app.getString(R.string.handle_taken); busy = false; return@launch
                    }
                    app.social.createProfile(name, handle, bio, avatar, null)
                    if (first) {
                        app.settings.update { it.copy(onboardingDone = true) }
                        app.engine.startGenesis()
                        app.engine.acquire(SimulationEngine.HOLDER_UI)
                        nav.goClear(Routes.GENESIS)
                    } else {
                        nav.goClear(Routes.MAIN)
                    }
                }
            })
        }
    }
}

@Composable
private fun ProgressLine(label: String, value: Int, target: Int) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row {
            Text(label, style = TextStyles.body, modifier = Modifier.weight(1f))
            Text("${value.coerceAtMost(target)}/$target", style = TextStyles.bodySecondary)
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(2.dp).background(Palette.Divider)) {
            Box(Modifier.fillMaxWidth((value.toFloat() / target.coerceAtLeast(1)).coerceIn(0f, 1f)).height(2.dp).background(Palette.White))
        }
    }
}

@Composable
fun GenesisScreen(nav: Nav) {
    val app = LocalApp.current
    var snap by remember { mutableStateOf<ai.silksocial.app.sim.GenesisSnapshot?>(null) }
    val error by app.engine.lastError.collectAsState()
    val aiStatus by app.ai.status.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            snap = app.engine.genesisSnapshot()
            delay(800)
        }
    }
    val s = snap
    val ready = s != null && s.feed >= minOf(6, s.coreTarget.coerceAtLeast(2))
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp)) {
        Spacer(Modifier.height(40.dp))
        Text(stringResource(R.string.genesis_title), style = TextStyles.headline)
        Text(stringResource(R.string.genesis_desc), style = TextStyles.bodySecondary, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(32.dp))
        if (s != null) {
            ProgressLine(stringResource(R.string.genesis_core), s.core, s.coreTarget)
            ProgressLine(stringResource(R.string.genesis_feed), s.feed, s.feedTarget)
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (aiStatus.busy > 0) { PulseDots(); Spacer(Modifier.width(12.dp)) }
            Text(
                stringResource(if (aiStatus.busy > 0) R.string.genesis_working else R.string.genesis_waiting),
                style = TextStyles.small,
            )
        }
        error?.let {
            Text(
                stringResource(R.string.ai_error, it), style = TextStyles.small.copy(color = Palette.White),
                modifier = Modifier.padding(top = 16.dp).clip(RoundedCornerShape(6.dp)),
            )
            Text(
                stringResource(R.string.open_ai_settings), style = TextStyles.label,
                modifier = Modifier.padding(top = 8.dp).clickable { nav.go(Routes.mode(true)) },
            )
        }
        Spacer(Modifier.weight(1f))
        Text(stringResource(R.string.genesis_hint), style = TextStyles.small)
        Spacer(Modifier.height(16.dp))
        PillButton(
            stringResource(R.string.enter), enabled = ready, modifier = Modifier.fillMaxWidth(), height = 48.dp,
            onClick = { app.engine.clearError(); nav.goClear(Routes.MAIN) },
        )
        if (!ready) {
            PillButton(stringResource(R.string.enter_now), style = ButtonStyle.TEXT, modifier = Modifier.fillMaxWidth(), onClick = { nav.goClear(Routes.MAIN) })
        }
    }
}
