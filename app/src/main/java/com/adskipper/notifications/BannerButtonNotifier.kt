package com.adskipper.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.adskipper.R

/**
 * Постоянное уведомление, пока кнопка разметки ◎ включена.
 *
 * Из него можно выключить кнопку одним тапом — не заходя в приложение.
 * Уведомление тихое и обновляется с тем же id, так что не мозолит глаза.
 */
object BannerButtonNotifier {

    private const val TAG = "AdSkipper"
    private const val CHANNEL_ID = "banner_button"
    private const val NOTIFICATION_ID = 1001

    const val ACTION_DISABLE = "com.adskipper.action.DISABLE_BANNER_BUTTON"

    fun show(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Log.i(TAG, "banner notification skipped: no POST_NOTIFICATIONS")
            return
        }

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Кнопка разметки",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Уведомление с кнопкой отключения разметки баннера"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)

        val disable = PendingIntent.getBroadcast(
            context,
            1,
            Intent(context, BannerButtonReceiver::class.java).setAction(ACTION_DISABLE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(
                context,
                2,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_skip)
            .setContentTitle("AdSkipper")
            .setContentText("Кнопка разметки ◎ включена")
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(null, "Отключить кнопку", disable).build(),
            )
        if (open != null) builder.setContentIntent(open)

        manager.notify(NOTIFICATION_ID, builder.build())
    }

    fun hide(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }
}
