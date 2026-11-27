package ai.silksocial.app

import ai.silksocial.app.ai.AiGateway
import ai.silksocial.app.background.BackgroundScheduler
import ai.silksocial.app.background.Notifier
import ai.silksocial.app.data.db.AppDatabase
import ai.silksocial.app.data.repo.MediaStore
import ai.silksocial.app.data.repo.NotificationRepository
import ai.silksocial.app.data.repo.SocialRepository
import ai.silksocial.app.data.settings.SecureKeyStore
import ai.silksocial.app.data.settings.SettingsRepository
import ai.silksocial.app.sim.AvatarResolver
import ai.silksocial.app.sim.MediaSearch
import ai.silksocial.app.sim.PersonaFactory
import ai.silksocial.app.sim.SimulationEngine
import ai.silksocial.app.sim.WebPageScraper
import ai.silksocial.app.sim.World
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Manual dependency container. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db = AppDatabase.build(context)
    val settings = SettingsRepository(context, appScope)
    val keys = SecureKeyStore(context)
    val ai = AiGateway(settings, keys)
    val media = MediaStore(context, ai.http)
    val webScraper = WebPageScraper(appContext)
    val mediaSearch = MediaSearch(
        http = ai.http,
        webScraper = webScraper,
        localFolderProvider = { uri -> media.listLocalFolderImages(uri) },
        blockedUrlsFile = java.io.File(context.filesDir, "blocked_images.txt"),
    )
    val notifier = Notifier(context)
    val notifications = NotificationRepository(db, settings, notifier)
    val avatars = AvatarResolver(ai.http, db.bots(), context.filesDir, mediaSearch, settings)
    val personas = PersonaFactory(db.bots())
    val world = World(db, settings, ai, personas, avatars, media, mediaSearch, notifications, appScope)
    val engine = SimulationEngine(world)
    val social = SocialRepository(db, settings, world, engine, avatars, media, appScope)
    val background = BackgroundScheduler(context, settings, engine)

    fun getString(@androidx.annotation.StringRes id: Int, vararg args: Any): String =
        if (args.isEmpty()) appContext.getString(id) else appContext.getString(id, *args)
}
