package ai.silksocial.app.background

import ai.silksocial.app.MainActivity
import ai.silksocial.app.R
import ai.silksocial.app.data.db.NotifKind
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** System notifications: one aggregated activity notification and the foreground service notification. */
class Notifier(private val context: Context) {
    companion object {
        const val CHANNEL_ACTIVITY = "activity"
        const val CHANNEL_SERVICE = "simulation"
        const val ID_ACTIVITY = 1001
        const val ID_SERVICE = 1002
    }

    private var likes = 0
    private var replies = 0
    private var follows = 0
    private var other = 0

    fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ACTIVITY, context.getString(R.string.channel_activity), NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, context.getString(R.string.channel_service), NotificationManager.IMPORTANCE_MIN)
                .apply { setShowBadge(false) }
        )
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open", "notifications"),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    @Synchronized
    fun onNewActivity(kind: String, delta: Int) {
        when (kind) {
            NotifKind.LIKE -> likes += delta
            NotifKind.REPLY, NotifKind.MENTION -> replies += delta
            NotifKind.FOLLOW -> follows += delta
            else -> other += delta
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val parts = buildList {
            if (likes > 0) add(context.resources.getQuantityString(R.plurals.n_likes, likes, likes))
            if (replies > 0) add(context.resources.getQuantityString(R.plurals.n_replies, replies, replies))
            if (follows > 0) add(context.resources.getQuantityString(R.plurals.n_followers, follows, follows))
            if (other > 0) add(context.resources.getQuantityString(R.plurals.n_other, other, other))
        }
        val n = NotificationCompat.Builder(context, CHANNEL_ACTIVITY)
            .setSmallIcon(R.drawable.ic_stat_mark)
            .setContentTitle(context.getString(R.string.notif_new_activity))
            .setContentText(parts.joinToString(" · "))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(ID_ACTIVITY, n) }
    }

    @Synchronized
    fun clearActivity() {
        likes = 0; replies = 0; follows = 0; other = 0
        NotificationManagerCompat.from(context).cancel(ID_ACTIVITY)
    }

    fun serviceNotification(text: String) = NotificationCompat.Builder(context, CHANNEL_SERVICE)
        .setSmallIcon(R.drawable.ic_stat_mark)
        .setContentTitle(context.getString(R.string.app_name))
        .setContentText(text)
        .setContentIntent(openAppIntent())
        .setOngoing(true)
        .setSilent(true)
        .build()
}
