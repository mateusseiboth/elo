package br.com.capivapp.connect.plugin.screen

import android.app.Notification
import android.content.Context
import android.content.Intent
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.serialization.json.put

/** Pedido de espelhamento vindo do PC. */
data class ScreenRequest(val deviceId: String, val deviceName: String, val maxSize: Int, val bitrate: Int)

/**
 * Espelha a tela no PC (MediaProjection + H.264) e recebe toques e teclas pelo serviço de
 * acessibilidade. O Android pede o consentimento do usuário a cada sessão.
 */
class ScreenPlugin(private val context: Context) : Plugin() {
    override val key = "screen"
    override val titleRes = R.string.plugin_screen
    override val descriptionRes = R.string.plugin_screen_description
    override val outgoingTypes = setOf(PacketTypes.ELO_SCREEN)
    override val handlers = mapOf(
        PacketTypes.ELO_SCREEN_REQUEST to PacketHandler { device, packet, _ -> onRequest(device, packet) },
        PacketTypes.ELO_SCREEN_INPUT to PacketHandler { device, packet, _ -> onInput(device, packet) },
    )

    @Volatile var pending: ScreenRequest? = null
        private set

    override fun onDisconnected(device: Device) {
        if (ScreenStreamService.activeDevice == device.id) ScreenStreamService.stop(context)
    }

    private fun onRequest(device: Device, packet: Packet) {
        if (packet.bool("stop") == true) {
            pending = null
            Notifier.cancel(context, NOTIFICATION_ID)
            ScreenStreamService.stop(context)
            return
        }
        if (packet.bool("start") != true) return
        val request = ScreenRequest(
            deviceId = device.id,
            deviceName = device.name,
            maxSize = packet.int("maxSize")?.coerceIn(320, 4096) ?: DEFAULT_MAX_SIZE,
            bitrate = packet.int("bitrate")?.coerceIn(500_000, 40_000_000) ?: DEFAULT_BITRATE,
        )
        pending = request
        val open = Notifier.activityIntent(context, NOTIFICATION_ID, Intent(context, ScreenCaptureActivity::class.java))
        val notification = Notification.Builder(context, NotificationChannels.REQUESTS)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(context.getString(R.string.screen_request_title, request.deviceName))
            .setContentText(context.getString(R.string.screen_request_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        Notifier.show(context, NOTIFICATION_ID, notification)
    }

    fun consumePending(): ScreenRequest? {
        Notifier.cancel(context, NOTIFICATION_ID)
        return pending.also { pending = null }
    }

    /** Toques só valem de quem está recebendo a tela. */
    private fun onInput(device: Device, packet: Packet) {
        if (ScreenStreamService.activeDevice != device.id) return
        EloAccessibilityService.instance?.apply(packet)
    }

    fun sendStopped(deviceId: String) {
        Elo.registry.find(deviceId)?.send(Packet.create(PacketTypes.ELO_SCREEN) { put("streaming", false) })
    }

    private companion object {
        const val NOTIFICATION_ID = 11
        const val DEFAULT_MAX_SIZE = 1280
        const val DEFAULT_BITRATE = 6_000_000
    }
}
