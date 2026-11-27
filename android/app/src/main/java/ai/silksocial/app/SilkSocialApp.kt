package ai.silksocial.app

import android.app.Application
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import ai.silksocial.app.data.repo.AppVisibility
import ai.silksocial.app.data.repo.ImageRefererRegistry
import ai.silksocial.app.sim.SimulationEngine
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class SilkSocialApp : Application(), ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.notifier.createChannels()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                AppVisibility.foreground = true
                container.notifier.clearActivity()
                container.engine.acquire(SimulationEngine.HOLDER_UI)
            }

            override fun onStop(owner: LifecycleOwner) {
                AppVisibility.foreground = false
                container.engine.release(SimulationEngine.HOLDER_UI)
                container.appScope.launch {
                    container.settings.update { it.copy(lastActiveAt = System.currentTimeMillis()) }
                }
            }
        })
        container.background.apply()
        // Re-pick avatars that the old topic-word search chose (banners, charts, sketches) once.
        container.world.mediaScope.launch { runCatching { container.avatars.upgradeLegacyTopicAvatars() } }
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient {
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    val orig = chain.request()
                    val builder = orig.newBuilder()
                        .header(
                            "User-Agent",
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                        )
                        .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                    if (orig.header("Referer").isNullOrBlank()) {
                        ImageRefererRegistry.refererFor(orig.url.toString())?.let { builder.header("Referer", it) }
                    }
                    chain.proceed(builder.build())
                }
                .build()
        }
        .components {
            if (Build.VERSION.SDK_INT >= 28) {
                add(ImageDecoderDecoder.Factory())
            } else {
                add(GifDecoder.Factory())
            }
        }
        .crossfade(true)
        .build()
}
