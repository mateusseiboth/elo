package br.com.capivapp.connect.core

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicInteger

/** Atalhos para notificações: ids únicos, `PendingIntent` e checagem de permissão. */
object Notifier {
    private val nextId = AtomicInteger(1000)

    fun newId(): Int = nextId.incrementAndGet()

    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    fun show(context: Context, id: Int, notification: Notification) {
        if (!canNotify(context)) return
        context.getSystemService(NotificationManager::class.java).notify(id, notification)
    }

    fun show(context: Context, tag: String, id: Int, notification: Notification) {
        if (!canNotify(context)) return
        context.getSystemService(NotificationManager::class.java).notify(tag, id, notification)
    }

    fun cancel(context: Context, id: Int) = context.getSystemService(NotificationManager::class.java).cancel(id)

    fun cancel(context: Context, tag: String, id: Int) =
        context.getSystemService(NotificationManager::class.java).cancel(tag, id)

    fun activityIntent(context: Context, requestCode: Int, intent: Intent): PendingIntent =
        PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun serviceIntent(context: Context, requestCode: Int, intent: Intent): PendingIntent =
        PendingIntent.getService(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun broadcastIntent(context: Context, requestCode: Int, intent: Intent, mutable: Boolean = false): PendingIntent {
        val mutability = if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutability)
    }
}
