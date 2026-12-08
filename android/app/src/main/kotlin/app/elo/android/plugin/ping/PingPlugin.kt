package app.elo.android.plugin.ping

import android.app.Notification
import android.content.Context
import app.elo.android.Elo
import app.elo.android.R
import app.elo.android.core.NotificationChannels
import app.elo.android.core.Notifier
import app.elo.android.device.Device
import app.elo.android.plugin.PacketHandler
import app.elo.android.plugin.Plugin
import app.elo.protocol.Packet
import app.elo.protocol.PacketTypes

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
