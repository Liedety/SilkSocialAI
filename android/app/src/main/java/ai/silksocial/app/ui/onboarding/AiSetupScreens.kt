package ai.silksocial.app.ui.onboarding

import ai.silksocial.app.R
import ai.silksocial.app.ai.ModelCatalogParser
import ai.silksocial.app.ai.ModelInfo
import ai.silksocial.app.ai.ProviderCatalog
import ai.silksocial.app.ai.await
import ai.silksocial.app.ai.lenientJson
import ai.silksocial.app.data.settings.AiMode
import ai.silksocial.app.ui.components.ButtonStyle
import ai.silksocial.app.ui.components.Divider
import ai.silksocial.app.ui.components.Field
import ai.silksocial.app.ui.components.PillButton
import ai.silksocial.app.ui.components.PulseDots
import ai.silksocial.app.ui.components.TopBar
import ai.silksocial.app.ui.nav.LocalApp
import ai.silksocial.app.ui.nav.Nav
import ai.silksocial.app.ui.nav.Routes
import ai.silksocial.app.ui.theme.Palette
import ai.silksocial.app.ui.theme.TextStyles
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.ChevronRight
import com.composables.icons.lucide.Cloud
import com.composables.icons.lucide.Eye
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.QrCode
import com.composables.icons.lucide.Server
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request

/** Transient state shared by the AI setup screens. */
class SetupDraft {
    var providerId by mutableStateOf("openrouter")
    var apiKey by mutableStateOf("")
    var customUrl by mutableStateOf("")
    val models = mutableStateListOf<ModelInfo>()
    var textModel by mutableStateOf("")
    var visionModel by mutableStateOf("")
}

@Composable
fun OptionCard(icon: ImageVector, title: String, body: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .border(BorderStroke(1.dp, Palette.Divider), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Palette.White, modifier = Modifier.size(26.dp))
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, style = TextStyles.label.copy(fontSize = 17.sp))
            Text(body, style = TextStyles.bodySecondary, modifier = Modifier.padding(top = 4.dp))
        }
        Icon(Lucide.ChevronRight, null, tint = Palette.Secondary, modifier = Modifier.size(20.dp))
    }
}

@Composable
fun ModeSelectScreen(nav: Nav, draft: SetupDraft, fromSettings: Boolean) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        if (fromSettings) TopBar(stringResource(R.string.ai_setup), onBack = nav::back)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
            if (!fromSettings) {
                Spacer(Modifier.height(40.dp))
                Text(stringResource(R.string.app_name), style = TextStyles.small)
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.onb_title), style = TextStyles.headline)
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.onb_subtitle), style = TextStyles.bodySecondary)
                Spacer(Modifier.height(36.dp))
            }
            Text(stringResource(R.string.onb_choose_mode), style = TextStyles.section)
            Spacer(Modifier.height(12.dp))
            OptionCard(Lucide.Cloud, stringResource(R.string.mode_cloud), stringResource(R.string.mode_cloud_desc)) {
                nav.go(Routes.cloud(fromSettings))
            }
            Spacer(Modifier.height(12.dp))
            OptionCard(Lucide.Server, stringResource(R.string.mode_local), stringResource(R.string.mode_local_desc)) {
                nav.go(Routes.local(fromSettings))
            }
        }
    }
}

@Composable
fun CloudSetupScreen(nav: Nav, draft: SetupDraft, fromSettings: Boolean) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        if (fromSettings) {
            val s = app.settings.current
            if (s.providerId.isNotBlank()) draft.providerId = s.providerId
            draft.customUrl = s.customBaseUrl
            draft.textModel = s.textModel
            draft.visionModel = s.visionModel
        }
        if (draft.apiKey.isBlank()) draft.apiKey = app.keys.get(draft.providerId)
    }
    val provider = ProviderCatalog.byId(draft.providerId)
    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        TopBar(stringResource(R.string.cloud_title), onBack = nav::back)
        LazyColumn(Modifier.weight(1f)) {
            item { Text(stringResource(R.string.provider), style = TextStyles.section, modifier = Modifier.padding(16.dp)) }
            items(ProviderCatalog.all) { p ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (draft.providerId != p.id) {
                            draft.providerId = p.id
                            draft.textModel = ""
                            draft.visionModel = ""
                            draft.models.clear()
                        }
                        draft.apiKey = app.keys.get(p.id)
                        error = null
                    }.padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(p.name, style = TextStyles.body, modifier = Modifier.weight(1f))
                    if (p.id == draft.providerId) Icon(Lucide.Check, null, tint = Palette.White, modifier = Modifier.size(18.dp))
                }
            }
            item {
                Divider()
                Column(Modifier.padding(16.dp)) {
                    if (provider.id == ProviderCatalog.CUSTOM) {
                        Field(draft.customUrl, { draft.customUrl = it }, stringResource(R.string.base_url), placeholder = "https://host/v1", keyboardType = KeyboardType.Uri)
                        Spacer(Modifier.height(12.dp))
                    }
                    Field(
                        draft.apiKey, { draft.apiKey = it.trim() }, stringResource(R.string.api_key),
                        placeholder = provider.keyHint, password = true,
                        supporting = stringResource(R.string.api_key_hint),
                    )
                    if (error != null) Text(error!!, style = TextStyles.small.copy(color = Palette.White), modifier = Modifier.padding(top = 12.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            if (loading) { PulseDots(); Spacer(Modifier.width(12.dp)) }
            PillButton(
                stringResource(R.string.next),
                enabled = !loading && (draft.apiKey.isNotBlank() || provider.id == ProviderCatalog.CUSTOM),
                onClick = {
                    loading = true; error = null
                    scope.launch {
                        try {
                            val client = app.ai.clientFor(provider, draft.apiKey, draft.customUrl)
                            val models = client.listModels()
                            if (models.isEmpty()) throw IllegalStateException("No models")
                            draft.models.clear(); draft.models.addAll(models)
                            app.keys.set(provider.id, draft.apiKey)
                            nav.go(Routes.models("text", fromSettings))
                        } catch (e: Exception) {
                            error = e.message ?: e.javaClass.simpleName
                        } finally {
                            loading = false
                        }
                    }
                },
            )
        }
    }
}

@Composable
fun ModelPickerScreen(nav: Nav, draft: SetupDraft, kind: String, fromSettings: Boolean) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val vision = kind == "vision"
    var query by remember { mutableStateOf("") }
    var showAll by remember { mutableStateOf(false) }
    val filtered = draft.models.filter { m ->
        (query.isBlank() || m.id.contains(query, true) || m.name.contains(query, true)) &&
            (!vision || showAll || ModelCatalogParser.isVision(m))
    }
    val selectedRaw = if (vision) draft.visionModel else draft.textModel
    val selected = selectedRaw.takeIf { id -> draft.models.any { it.id == id } } ?: ""

    fun finish() {
        scope.launch {
            app.settings.update {
                it.copy(
                    aiMode = AiMode.CLOUD, providerId = draft.providerId, customBaseUrl = draft.customUrl,
                    textModel = draft.textModel, visionModel = draft.visionModel,
                )
            }
            if (fromSettings) {
                app.engine.retryNow()
                nav.backToSettings()
            } else {
                nav.go(Routes.profileNew(first = true))
            }
        }
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        TopBar(
            stringResource(if (vision) R.string.pick_vision_model else R.string.pick_text_model),
            onBack = nav::back,
            subtitle = stringResource(if (vision) R.string.step_2_of_2 else R.string.step_1_of_2),
        )
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(if (vision) R.string.vision_model_desc else R.string.text_model_desc), style = TextStyles.bodySecondary)
            Spacer(Modifier.height(12.dp))
            Field(query, { query = it }, stringResource(R.string.search), placeholder = stringResource(R.string.search_models))
            if (vision) {
                Text(
                    stringResource(if (showAll) R.string.show_vision_only else R.string.show_all_models),
                    style = TextStyles.small.copy(color = Palette.White),
                    modifier = Modifier.padding(top = 10.dp).clickable { showAll = !showAll },
                )
            }
        }
        Divider()
        LazyColumn(Modifier.weight(1f)) {
            items(filtered, key = { it.id }) { m ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (vision) draft.visionModel = m.id else draft.textModel = m.id
                    }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(m.name, style = TextStyles.body, maxLines = 1)
                        val meta = listOfNotNull(
                            m.id.takeIf { it != m.name },
                            m.contextLength?.let { "${it / 1000}K ctx" },
                        ).joinToString(" · ")
                        if (meta.isNotEmpty()) Text(meta, style = TextStyles.small, maxLines = 1)
                    }
                    if (ModelCatalogParser.isVision(m)) Icon(Lucide.Eye, null, tint = Palette.Secondary, modifier = Modifier.padding(horizontal = 8.dp).size(16.dp))
                    if (m.id == selected) Icon(Lucide.Check, null, tint = Palette.White, modifier = Modifier.size(18.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
            if (vision) {
                PillButton(stringResource(R.string.skip), style = ButtonStyle.TEXT, onClick = { draft.visionModel = ""; finish() })
                Spacer(Modifier.width(8.dp))
            }
            PillButton(
                stringResource(if (vision) R.string.done else R.string.next),
                enabled = selected.isNotBlank(),
                onClick = {
                    if (vision) finish() else {
                        val chosen = draft.models.firstOrNull { it.id == draft.textModel }
                        if (draft.visionModel.isBlank() && chosen != null && ModelCatalogParser.isVision(chosen)) {
                            draft.visionModel = draft.textModel
                        }
                        nav.go(Routes.models("vision", fromSettings))
                    }
                },
            )
        }
    }
}

data class PairInfo(val model: String?, val vision: Boolean, val recommendedBatch: Int = 0)

suspend fun probeLocal(app: ai.silksocial.app.AppContainer, url: String): PairInfo {
    val base = ProviderCatalog.normalizeLocalUrl(url)
    val root = base.removeSuffix("/v1")
    val pair = runCatching {
        val req = Request.Builder().url("$root/api/pair").header("Connection", "close").get().build()
        val (code, body) = app.ai.http.await(req)
        if (code !in 200..299) null else {
            val o = lenientJson.parseToJsonElement(body).jsonObject
            val batch = o["recommended_batch"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            PairInfo(o["model"]?.jsonPrimitive?.contentOrNull, o["vision"]?.jsonPrimitive?.contentOrNull == "true", batch)
        }
    }.getOrNull()
    if (pair != null) return pair
    // Any OpenAI compatible server (LM Studio, Ollama, llama.cpp server) also works.
    val req = Request.Builder().url("$base/models").header("Connection", "close").get().build()
    val (code, body) = app.ai.http.await(req)
    if (code !in 200..299) throw IllegalStateException("HTTP $code")
    val models = ModelCatalogParser.parseOpenAiModels(body)
    return PairInfo(models.firstOrNull()?.id, models.firstOrNull()?.let { ModelCatalogParser.isVision(it) } ?: false)
}

private fun isVirtualAdapterUrl(raw: String): Boolean {
    val lower = raw.lowercase()
    return listOf("192.168.56.", "192.168.122.", "192.168.99.", "192.168.137.").any { lower.contains(it) }
}

@Composable
fun LocalConnectScreen(nav: Nav, draft: SetupDraft, fromSettings: Boolean) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(app.settings.current.localUrl) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<PairInfo?>(null) }

    fun connect(target: String) {
        loading = true; error = null; info = null
        scope.launch {
            try {
                val result = probeLocal(app, target)
                info = result
                url = ProviderCatalog.normalizeLocalUrl(target)
            } catch (e: Exception) {
                val baseMsg = app.getString(R.string.local_failed, e.message ?: e.javaClass.simpleName)
                error = if (isVirtualAdapterUrl(target)) {
                    "$baseMsg\n\n${app.getString(R.string.local_virtualbox_hint)}"
                } else {
                    baseMsg
                }
            } finally {
                loading = false
            }
        }
    }

    if (scanning) {
        QrScanner(onResult = { scanning = false; connect(it) }, onClose = { scanning = false })
        return
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        TopBar(stringResource(R.string.local_title), onBack = nav::back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text(stringResource(R.string.local_desc), style = TextStyles.bodySecondary)
            Spacer(Modifier.height(20.dp))
            OptionCard(Lucide.QrCode, stringResource(R.string.scan_qr), stringResource(R.string.scan_qr_desc)) { scanning = true }
            Spacer(Modifier.height(20.dp))
            Field(url, { url = it }, stringResource(R.string.server_address), placeholder = "192.168.1.10:8095", keyboardType = KeyboardType.Uri)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillButton(stringResource(R.string.check_connection), style = ButtonStyle.OUTLINED, enabled = url.isNotBlank() && !loading, onClick = { connect(url) })
                if (loading) { Spacer(Modifier.width(12.dp)); PulseDots() }
            }
            info?.let {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.connected), style = TextStyles.label)
                Text(
                    stringResource(R.string.local_model, it.model ?: stringResource(R.string.no_model_loaded)) + "\n" +
                        stringResource(if (it.vision) R.string.vision_yes else R.string.vision_no),
                    style = TextStyles.bodySecondary, modifier = Modifier.padding(top = 4.dp),
                )
            }
            error?.let { Text(it, style = TextStyles.small.copy(color = Palette.White), modifier = Modifier.padding(top = 12.dp)) }
            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.local_help), style = TextStyles.small)
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
            PillButton(stringResource(R.string.next), enabled = info != null, onClick = {
                val i = info ?: return@PillButton
                scope.launch {
                    app.settings.update {
                        it.copy(
                            aiMode = AiMode.LOCAL, localUrl = url, localVision = i.vision, localModelName = i.model ?: "",
                            botsPerPage = if (!fromSettings && i.recommendedBatch in 2..12) i.recommendedBatch else it.botsPerPage,
                        )
                    }
                    if (fromSettings) {
                        app.engine.retryNow()
                        nav.backToSettings()
                    } else {
                        nav.go(Routes.profileNew(first = true))
                    }
                }
            })
        }
    }
}

@Composable
fun FullScreenBox(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize()) { content() }
