package ai.silksocial.app.ui.nav

import ai.silksocial.app.AppContainer
import ai.silksocial.app.ui.chats.ChatDetailScreen
import ai.silksocial.app.ui.compose.ComposeScreen
import ai.silksocial.app.ui.explore.ExploreScreen
import ai.silksocial.app.ui.home.MainScreen
import ai.silksocial.app.ui.home.rememberPostActions
import ai.silksocial.app.ui.media.ImageViewerScreen
import ai.silksocial.app.ui.onboarding.CloudSetupScreen
import ai.silksocial.app.ui.onboarding.CreateProfileScreen
import ai.silksocial.app.ui.onboarding.GenesisScreen
import ai.silksocial.app.ui.onboarding.LocalConnectScreen
import ai.silksocial.app.ui.onboarding.ModeSelectScreen
import ai.silksocial.app.ui.onboarding.ModelPickerScreen
import ai.silksocial.app.ui.onboarding.SetupDraft
import ai.silksocial.app.ui.post.PostDetailScreen
import ai.silksocial.app.ui.profile.BotEditorScreen
import ai.silksocial.app.ui.profile.BotProfileScreen
import ai.silksocial.app.ui.profile.EditProfileScreen
import ai.silksocial.app.ui.profile.ProfileScreen
import ai.silksocial.app.ui.settings.AiMediaScreen
import ai.silksocial.app.ui.settings.SavedBotsScreen
import ai.silksocial.app.ui.settings.SettingsScreen
import ai.silksocial.app.ui.theme.Palette
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import java.net.URLDecoder
import java.net.URLEncoder

val LocalApp = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }

object Routes {
    const val MODE = "onb/mode?settings={settings}"
    const val CLOUD = "onb/cloud?settings={settings}"
    const val MODELS = "onb/models/{kind}?settings={settings}"
    const val LOCAL = "onb/local?settings={settings}"
    const val PROFILE_NEW = "onb/profile?first={first}"
    const val GENESIS = "genesis"
    const val MAIN = "main"
    const val EXPLORE = "explore?q={q}"
    const val POST = "post/{id}"
    const val COMPOSE = "compose?replyTo={replyTo}&editId={editId}&quoteId={quoteId}"
    const val PROFILE = "profile/{id}"
    const val PROFILE_EDIT = "profile/{id}/edit"
    const val BOT = "bot/{id}"
    const val BOT_EDITOR = "bot_editor?botId={botId}"
    const val SETTINGS = "settings"
    const val SAVED_BOTS = "settings/bots"
    const val AI_MEDIA = "settings/ai_media"
    const val IMAGE = "image?path={path}"
    const val CHAT = "chat/{id}"

    fun mode(settings: Boolean) = "onb/mode?settings=$settings"
    fun cloud(settings: Boolean) = "onb/cloud?settings=$settings"
    fun models(kind: String, settings: Boolean) = "onb/models/$kind?settings=$settings"
    fun local(settings: Boolean) = "onb/local?settings=$settings"
    fun profileNew(first: Boolean) = "onb/profile?first=$first"
    fun explore(q: String = ""): String =
        if (q.isBlank()) "explore" else "explore?q=" + URLEncoder.encode(q, "UTF-8")
    fun post(id: String) = "post/$id"
    fun compose(replyTo: String? = null, editId: String? = null, quoteId: String? = null): String {
        val params = buildList {
            if (replyTo != null) add("replyTo=$replyTo")
            if (editId != null) add("editId=$editId")
            if (quoteId != null) add("quoteId=$quoteId")
        }
        return if (params.isEmpty()) "compose" else "compose?" + params.joinToString("&")
    }
    fun profile(id: Long) = "profile/$id"
    fun profileEdit(id: Long) = "profile/$id/edit"
    fun bot(id: String) = "bot/$id"
    fun botEditor(botId: String? = null): String =
        if (botId.isNullOrBlank()) "bot_editor" else "bot_editor?botId=$botId"
    fun chat(id: String) = "chat/$id"
    fun image(path: String) = "image?path=" + URLEncoder.encode(path, "UTF-8")
}

/** Navigation helpers passed to screens. */
class Nav(val controller: NavHostController) {
    fun back() { controller.popBackStack() }
    fun go(route: String) = controller.navigate(route) { launchSingleTop = true }
    fun goClear(route: String) = controller.navigate(route) {
        popUpTo(controller.graph.id) { inclusive = true }
        launchSingleTop = true
    }
    /** Returns to settings after the AI setup flow started from settings. */
    fun backToSettings() {
        if (!controller.popBackStack(Routes.SETTINGS, inclusive = false)) goClear(Routes.MAIN)
    }
}

@Composable
fun AppNavHost(container: AppContainer, openTarget: MutableState<String?>) {
    val controller = rememberNavController()
    val nav = remember(controller) { Nav(controller) }
    val draft = remember { SetupDraft() }
    val start = if (container.settings.current.onboardingDone) Routes.MAIN else Routes.mode(false)
    val boolArg = { name: String -> navArgument(name) { type = NavType.BoolType; defaultValue = false } }

    CompositionLocalProvider(LocalApp provides container) {
        Box(Modifier.fillMaxSize().background(Palette.Black)) {
            NavHost(
                navController = controller,
                startDestination = start,
                enterTransition = { slideInHorizontally(tween(220)) { it / 6 } + fadeIn(tween(180)) },
                exitTransition = { slideOutHorizontally(tween(180)) { -it / 10 } + fadeOut(tween(140)) },
                popEnterTransition = { slideInHorizontally(tween(200)) { -it / 8 } + fadeIn(tween(160)) },
                popExitTransition = { slideOutHorizontally(tween(200)) { it / 6 } + fadeOut(tween(160)) },
            ) {
                composable(Routes.MODE, listOf(boolArg("settings"))) {
                    ModeSelectScreen(nav, draft, it.arguments?.getBoolean("settings") ?: false)
                }
                composable(Routes.CLOUD, listOf(boolArg("settings"))) {
                    CloudSetupScreen(nav, draft, it.arguments?.getBoolean("settings") ?: false)
                }
                composable(Routes.MODELS, listOf(navArgument("kind") { type = NavType.StringType }, boolArg("settings"))) {
                    ModelPickerScreen(nav, draft, it.arguments?.getString("kind") ?: "text", it.arguments?.getBoolean("settings") ?: false)
                }
                composable(Routes.LOCAL, listOf(boolArg("settings"))) {
                    LocalConnectScreen(nav, draft, it.arguments?.getBoolean("settings") ?: false)
                }
                composable(Routes.PROFILE_NEW, listOf(boolArg("first"))) {
                    CreateProfileScreen(nav, it.arguments?.getBoolean("first") ?: false)
                }
                composable(Routes.GENESIS) { GenesisScreen(nav) }
                composable(Routes.MAIN) { MainScreen(nav, openTarget) }
                composable(
                    Routes.EXPLORE,
                    listOf(navArgument("q") { type = NavType.StringType; nullable = true; defaultValue = "" }),
                ) {
                    val rawQ = it.arguments?.getString("q") ?: ""
                    val decoded = runCatching { URLDecoder.decode(rawQ, "UTF-8") }.getOrDefault(rawQ)
                    ExploreScreen(nav, actions = rememberPostActions(nav), initialQuery = decoded, showBack = true)
                }
                composable(Routes.POST, listOf(navArgument("id") { type = NavType.StringType })) {
                    PostDetailScreen(nav, it.arguments?.getString("id") ?: "")
                }
                composable(
                    Routes.COMPOSE,
                    listOf(
                        navArgument("replyTo") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("editId") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("quoteId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    ),
                ) {
                    ComposeScreen(
                        nav,
                        it.arguments?.getString("replyTo"),
                        it.arguments?.getString("editId"),
                        it.arguments?.getString("quoteId"),
                    )
                }
                composable(Routes.PROFILE, listOf(navArgument("id") { type = NavType.LongType })) {
                    ProfileScreen(nav, it.arguments?.getLong("id") ?: 0)
                }
                composable(Routes.PROFILE_EDIT, listOf(navArgument("id") { type = NavType.LongType })) {
                    EditProfileScreen(nav, it.arguments?.getLong("id") ?: 0)
                }
                composable(Routes.BOT, listOf(navArgument("id") { type = NavType.StringType })) {
                    BotProfileScreen(nav, it.arguments?.getString("id") ?: "")
                }
                composable(
                    Routes.BOT_EDITOR,
                    listOf(navArgument("botId") { type = NavType.StringType; nullable = true; defaultValue = null }),
                ) {
                    BotEditorScreen(nav, it.arguments?.getString("botId"))
                }
                composable(Routes.SETTINGS) { SettingsScreen(nav) }
                composable(Routes.SAVED_BOTS) { SavedBotsScreen(nav) }
                composable(Routes.AI_MEDIA) { AiMediaScreen(nav) }
                composable(Routes.IMAGE, listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" })) {
                    ImageViewerScreen(nav, it.arguments?.getString("path") ?: "")
                }
                composable(Routes.CHAT, listOf(navArgument("id") { type = NavType.StringType })) {
                    ChatDetailScreen(nav, it.arguments?.getString("id") ?: "")
                }
            }
        }
    }
}
