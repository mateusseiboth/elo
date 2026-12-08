package br.com.capivapp.connect.plugin.share

import android.app.Notification
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.os.Handler
import android.os.Looper
import android.util.Patterns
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

/** Compartilhar arquivos, links e texto nos dois sentidos. */
class SharePlugin(private val context: Context) : Plugin() {
    override val key = "share"
    override val titleRes = R.string.plugin_share
    override val descriptionRes = R.string.plugin_share_description
    override val outgoingTypes = setOf(PacketTypes.SHARE_REQUEST, PacketTypes.SHARE_REQUEST_UPDATE)
    override val handlers = mapOf(
        PacketTypes.SHARE_REQUEST to PacketHandler(::onShareRequest),
        PacketTypes.SHARE_REQUEST_UPDATE to PacketHandler { device, packet, _ -> receiver.updateTotals(device, packet) },
    )

    private val receiver = FileReceiver(context)
    val sender = FileSender(context)
    private val main = Handler(Looper.getMainLooper())

    /** O que chegou: cada chave do corpo tem seu tratamento. */
    private val strategies: List<Pair<String, (Device, Packet, IncomingPayload?) -> Unit>> = listOf(
        "filename" to { device, packet, payload -> receiveFile(device, packet, payload) },
        "url" to { device, packet, _ -> receiveUrl(device, packet.string("url").orEmpty()) },
        "text" to { device, packet, _ -> receiveText(device, packet.string("text").orEmpty()) },
    )

    private fun onShareRequest(device: Device, packet: Packet, payload: IncomingPayload?) {
        strategies.firstOrNull { (field, _) -> packet.has(field) }?.second?.invoke(device, packet, payload)
    }

    private fun receiveFile(device: Device, packet: Packet, payload: IncomingPayload?) {
        val source = payload ?: return
        Elo.scope.launch { receiver.receive(device, packet, source) }
    }

    private fun receiveUrl(device: Device, url: String) {
        if (url.isEmpty()) return
        val open = Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        notify(context.getString(R.string.share_url_title, device.name), url, open)
    }

    private fun receiveText(device: Device, text: String) {
        if (text.isEmpty()) return
        main.post {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(context.getString(R.string.app_name), text))
        }
        notify(context.getString(R.string.share_text_title, device.name), text, null)
    }

    private fun notify(title: String, text: String, open: Intent?) {
        val builder = Notification.Builder(context, NotificationChannels.TRANSFERS)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
        open?.let { builder.setContentIntent(Notifier.activityIntent(context, Notifier.newId(), it)) }
        Notifier.show(context, Notifier.newId(), builder.build())
    }

    fun sendText(deviceId: String, text: String) {
        val device = Elo.registry.find(deviceId) ?: return
        val field = if (Patterns.WEB_URL.matcher(text.trim()).matches()) "url" else "text"
        device.send(Packet.create(PacketTypes.SHARE_REQUEST) { put(field, text.trim()) })
    }

    fun sendFiles(deviceId: String, uris: List<Uri>) {
        val device = Elo.registry.find(deviceId) ?: return
        sender.send(device, uris)
    }
}
