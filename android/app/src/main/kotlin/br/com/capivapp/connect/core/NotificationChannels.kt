package br.com.capivapp.connect.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import br.com.capivapp.connect.R

/** Canais de notificação do app. */
object NotificationChannels {
    const val SERVICE = "service"
    const val PAIRING = "pairing"
    const val TRANSFERS = "transfers"
    const val MESSAGES = "messages"
    const val PC_NOTIFICATIONS = "pc_notifications"
    const val FIND_MY_PHONE = "find_my_phone"
    const val MEDIA = "media"
    const val REQUESTS = "requests"

    fun create(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channels = listOf(
            NotificationChannel(SERVICE, context.getString(R.string.channel_service), NotificationManager.IMPORTANCE_MIN),
            NotificationChannel(PAIRING, context.getString(R.string.channel_pairing), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(TRANSFERS, context.getString(R.string.channel_transfers), NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(MESSAGES, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(PC_NOTIFICATIONS, context.getString(R.string.channel_pc_notifications), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(FIND_MY_PHONE, context.getString(R.string.channel_find_my_phone), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(MEDIA, context.getString(R.string.channel_media), NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(REQUESTS, context.getString(R.string.channel_requests), NotificationManager.IMPORTANCE_HIGH),
        )
        manager.createNotificationChannels(channels)
    }
}
