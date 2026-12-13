package br.com.capivapp.connect.plugin.notifications

import br.com.capivapp.connect.core.AppLocale
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ouvinte de notificações do sistema. Também é a chave que o Android exige para ler as sessões
 * de mídia dos outros apps (plugin de mídia no sentido celular → PC).
 */
class EloNotificationListener : NotificationListenerService() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onListenerConnected() {
        instance.value = this
        sink?.onListenerReady(this)
    }

    override fun onListenerDisconnected() {
        instance.value = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        sink?.onPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        sink?.onRemoved(sbn)
    }

    /** Quem quer saber das notificações (o plugin, se estiver ligado). */
    interface Sink {
        fun onListenerReady(listener: EloNotificationListener)

        fun onPosted(sbn: StatusBarNotification)

        fun onRemoved(sbn: StatusBarNotification)
    }

    companion object {
        @Volatile var sink: Sink? = null

        private val instance = MutableStateFlow<EloNotificationListener?>(null)
        val current: StateFlow<EloNotificationListener?> = instance.asStateFlow()

        fun component(context: Context) = ComponentName(context, EloNotificationListener::class.java)

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            return enabled.split(':').mapNotNull(ComponentName::unflattenFromString).any { it == component(context) }
        }
    }
}
