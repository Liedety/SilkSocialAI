package ai.silksocial.app

import android.app.Application
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import ai.silksocial.app.data.repo.AppVisibility
import ai.silksocial.app.sim.SimulationEngine
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import kotlinx.coroutines.launch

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
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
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
