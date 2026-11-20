package ai.silksocial.app.background

import ai.silksocial.app.R
import ai.silksocial.app.SilkSocialApp
import ai.silksocial.app.data.settings.BackgroundMode
import ai.silksocial.app.data.settings.SettingsRepository
import ai.silksocial.app.sim.SimulationEngine
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Real time mode: keeps the simulation loop alive with an ongoing notification. */
class SimulationService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as SilkSocialApp).container
        val notification = container.notifier.serviceNotification(getString(R.string.service_running))
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        runCatching { ServiceCompat.startForeground(this, Notifier.ID_SERVICE, notification, type) }
            .onFailure { stopSelf(); return START_NOT_STICKY }
        container.engine.acquire(SimulationEngine.HOLDER_SERVICE)
        return START_STICKY
    }

    override fun onDestroy() {
        (application as SilkSocialApp).container.engine.release(SimulationEngine.HOLDER_SERVICE)
        super.onDestroy()
    }
}

/** Economy mode: wakes up every 15 minutes, catches up and generates pending reactions. */
class SimulationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as SilkSocialApp).container
        if (!container.settings.current.backgroundEnabled) return Result.success()
        container.engine.runBatch(maxMs = 8 * 60_000L)
        return Result.success()
    }
}

class BackgroundScheduler(
    private val context: Context,
    private val settings: SettingsRepository,
    private val engine: SimulationEngine,
) {
    private val workName = "simulation"

    /** Applies the current background settings: service, periodic work or nothing. */
    fun apply() {
        val s = settings.current
        val wm = WorkManager.getInstance(context)
        val serviceIntent = Intent(context, SimulationService::class.java)
        if (!s.backgroundEnabled || !s.onboardingDone) {
            wm.cancelUniqueWork(workName)
            context.stopService(serviceIntent)
            return
        }
        val request = PeriodicWorkRequestBuilder<SimulationWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(workName, ExistingPeriodicWorkPolicy.UPDATE, request)
        if (s.backgroundMode == BackgroundMode.REALTIME) {
            runCatching { ContextCompat.startForegroundService(context, serviceIntent) }
        } else {
            context.stopService(serviceIntent)
        }
    }
}
