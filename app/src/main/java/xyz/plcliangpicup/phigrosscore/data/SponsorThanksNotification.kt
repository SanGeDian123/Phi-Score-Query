package xyz.plcliangpicup.phigrosscore.data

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
import xyz.plcliangpicup.phigrosscore.MainActivity
import xyz.plcliangpicup.phigrosscore.R

internal object SponsorThanksNotification {
    private const val CHANNEL = "sponsor_thanks"
    private const val PREFERENCES = "sponsor_thanks_delivered"
    private const val KEEP_MS = 14L * 24L * 60L * 60L * 1000L
    private val EVENT_ID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

    @Synchronized
    fun publish(context: Context, events: List<String>, stillSignedIn: () -> Boolean) {
        if (events.isEmpty() || !stillSignedIn()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) return
        val notifications = NotificationManagerCompat.from(context)
        if (!notifications.areNotificationsEnabled()) return
        val system = context.getSystemService(NotificationManager::class.java)
        system.createNotificationChannel(NotificationChannel(CHANNEL, "PSQ 赞助通知", NotificationManager.IMPORTANCE_DEFAULT))
        if (system.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
        val seen = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val cleanup = seen.edit()
        seen.all.forEach { (key, time) -> if (time is Long && time < now - KEEP_MS) cleanup.remove(key) }
        cleanup.apply()
        val intent = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        for (id in events.distinct()) {
            if (!stillSignedIn()) return
            if (!EVENT_ID.matches(id) || seen.contains(id)) continue
            val posted = runCatching {
                notifications.notify("sponsor_thanks:$id", 0,
                    NotificationCompat.Builder(context, CHANNEL)
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle("感谢您支持 PSQ！")
                        .setContentText("您的赞助权益已生效。")
                        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                        .setOnlyAlertOnce(true)
                        .setAutoCancel(true)
                        .setContentIntent(intent)
                        .build())
            }.isSuccess
            if (posted) seen.edit().putLong(id, now).apply()
        }
    }

    @Synchronized
    fun clearVisible(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter { it.tag?.startsWith("sponsor_thanks:") == true }
            .forEach { manager.cancel(it.tag, it.id) }
    }
}
