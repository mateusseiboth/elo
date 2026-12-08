package br.com.capivapp.connect.plugin.ping

import android.app.Notification
import android.content.Context
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes

class PingPlugin(private val context: Context) : Plugin() {
    override val key = "ping"
    override val titleRes = R.string.plugin_ping
    override val descriptionRes = R.string.plugin_ping_description
    override val outgoingTypes = setOf(PacketTypes.PING)
    override val handlers = mapOf(PacketTypes.PING to PacketHandler { device, packet, _ -> onPing(device, packet) })

    private fun onPing(device: Device, packet: Packet) {
        val notification = Notification.Builder(context, NotificationChannels.MESSAGES)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(device.name)
            .setContentText(packet.string("message") ?: context.getString(R.string.ping_received))
            .setAutoCancel(true)
            .build()
        Notifier.show(context, Notifier.newId(), notification)
    }

    fun sendPing(deviceId: String) {
        Elo.registry.find(deviceId)?.send(Packet.create(PacketTypes.PING))
    }
}
