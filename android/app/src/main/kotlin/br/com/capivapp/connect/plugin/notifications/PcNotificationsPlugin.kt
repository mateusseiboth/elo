package br.com.capivapp.connect.plugin.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.IncomingPayload
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

/** Mostra no celular as notificações do PC, com ações, resposta e dispensa sincronizada. */
class PcNotificationsPlugin(private val context: Context) : Plugin() {
    override val key = "pc_notifications"
    override val titleRes = R.string.plugin_pc_notifications
    override val descriptionRes = R.string.plugin_pc_notifications_description
    override val outgoingTypes = setOf(PacketTypes.NOTIFICATION_REQUEST, PacketTypes.NOTIFICATION_ACTION, PacketTypes.NOTIFICATION_REPLY)
    override val handlers = mapOf(PacketTypes.NOTIFICATION to PacketHandler(::onNotification))

    private val icons = LruCache<String, Bitmap>(ICON_CACHE)

    override fun onConnected(device: Device) {
        device.send(Packet.create(PacketTypes.NOTIFICATION_REQUEST) { put("request", true) })
    }

    private fun onNotification(device: Device, packet: Packet, payload: IncomingPayload?) {
        val id = packet.string("id") ?: return
        if (packet.bool("isCancel") == true) {
            Notifier.cancel(context, tagOf(device), id.hashCode())
            return
        }
        val hash = packet.string("payloadHash")
        if (payload == null || hash == null) {
            show(device, packet, id, hash?.let { icons.get(it) })
            return
        }
        Elo.scope.launch {
            val icon = runCatching { payload.readBytes() }.getOrNull()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            icon?.let { icons.put(hash, it) }
            show(device, packet, id, icon)
        }
    }

    private fun show(device: Device, packet: Packet, id: String, icon: Bitmap?) {
        val requestCode = (device.id + id).hashCode()
        val title = packet.string("title").orEmpty()
        val text = packet.string("text").orEmpty()
        val appName = packet.string("appName").orEmpty()
        val builder = NotificationCompat.Builder(context, NotificationChannels.PC_NOTIFICATIONS)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(title.ifEmpty { appName })
            .setContentText(text)
            .setSubText(context.getString(R.string.pc_notification_subtext, appName, device.name))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSilent(packet.bool("silent") == true)
            .setAutoCancel(true)
        icon?.let(builder::setLargeIcon)
        if (packet.bool("isClearable") != false) {
            builder.setDeleteIntent(broadcast(requestCode, PcNotificationActionReceiver.dismiss(context, device.id, id)))
        }
        packet.strings("actions").forEachIndexed { index, action ->
            val intent = PcNotificationActionReceiver.action(context, device.id, id, action, index)
            builder.addAction(0, action, broadcast(requestCode + index + 1, intent))
        }
        packet.string("requestReplyId")?.let { replyId -> builder.addAction(replyAction(requestCode, device, replyId)) }
        Notifier.show(context, tagOf(device), id.hashCode(), builder.build())
    }

    private fun replyAction(requestCode: Int, device: Device, replyId: String): NotificationCompat.Action {
        val input = RemoteInput.Builder(PcNotificationActionReceiver.KEY_REPLY)
            .setLabel(context.getString(R.string.action_reply))
            .build()
        val intent = PcNotificationActionReceiver.reply(context, device.id, replyId)
        val pending = Notifier.broadcastIntent(context, requestCode + REPLY_OFFSET, intent, mutable = true)
        return NotificationCompat.Action.Builder(0, context.getString(R.string.action_reply), pending).addRemoteInput(input).build()
    }

    private fun broadcast(requestCode: Int, intent: Intent) = Notifier.broadcastIntent(context, requestCode, intent)

    private fun tagOf(device: Device) = "pc:${device.id}"

    /** [index] é a posição da ação na lista do PC: duas ações com o mesmo título não se confundem. */
    fun sendAction(deviceId: String, key: String, action: String, index: Int?) = send(deviceId, PacketTypes.NOTIFICATION_ACTION) {
        put("key", key)
        put("action", action)
        index?.let { put("actionIndex", it) }
    }

    fun sendReply(deviceId: String, replyId: String, message: String) = send(deviceId, PacketTypes.NOTIFICATION_REPLY) {
        put("requestReplyId", replyId)
        put("message", message)
    }

    fun sendDismiss(deviceId: String, key: String) = send(deviceId, PacketTypes.NOTIFICATION_REQUEST) { put("cancel", key) }

    private fun send(deviceId: String, type: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        Elo.registry.find(deviceId)?.send(Packet.create(type, body))
    }

    private companion object {
        const val ICON_CACHE = 64
        const val REPLY_OFFSET = 100
    }
}

class PcNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val plugin = Elo.plugins.get<PcNotificationsPlugin>()
        val deviceId = intent.getStringExtra(EXTRA_DEVICE) ?: return
        val key = intent.getStringExtra(EXTRA_KEY) ?: return
        val strategies: Map<String, () -> Unit> = mapOf(
            ACTION_DISMISS to { plugin.sendDismiss(deviceId, key) },
            ACTION_INVOKE to { onInvoke(plugin, deviceId, key, intent) },
            ACTION_REPLY to { onReply(context, plugin, deviceId, key, intent) },
        )
        strategies[intent.action]?.invoke()
    }

    private fun onInvoke(plugin: PcNotificationsPlugin, deviceId: String, key: String, intent: Intent) {
        val index = intent.getIntExtra(EXTRA_INDEX, NO_INDEX).takeIf { it != NO_INDEX }
        plugin.sendAction(deviceId, key, intent.getStringExtra(EXTRA_ACTION).orEmpty(), index)
    }

    private fun onReply(context: Context, plugin: PcNotificationsPlugin, deviceId: String, replyId: String, intent: Intent) {
        val message = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString() ?: return
        plugin.sendReply(deviceId, replyId, message)
        android.widget.Toast.makeText(context, R.string.reply_sent, android.widget.Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val KEY_REPLY = "reply"
        private const val EXTRA_DEVICE = "device"
        private const val EXTRA_KEY = "key"
        private const val EXTRA_ACTION = "action"
        private const val EXTRA_INDEX = "index"
        private const val NO_INDEX = -1
        private const val ACTION_DISMISS = "br.com.capivapp.connect.PC_NOTIFICATION_DISMISS"
        private const val ACTION_INVOKE = "br.com.capivapp.connect.PC_NOTIFICATION_ACTION"
        private const val ACTION_REPLY = "br.com.capivapp.connect.PC_NOTIFICATION_REPLY"

        private fun base(context: Context, action: String, deviceId: String, key: String) =
            Intent(context, PcNotificationActionReceiver::class.java).setAction(action).putExtra(EXTRA_DEVICE, deviceId).putExtra(EXTRA_KEY, key)

        fun dismiss(context: Context, deviceId: String, key: String) = base(context, ACTION_DISMISS, deviceId, key)

        fun action(context: Context, deviceId: String, key: String, action: String, index: Int) =
            base(context, ACTION_INVOKE, deviceId, key).putExtra(EXTRA_ACTION, action).putExtra(EXTRA_INDEX, index)

        fun reply(context: Context, deviceId: String, replyId: String) = base(context, ACTION_REPLY, deviceId, replyId)
    }
}
