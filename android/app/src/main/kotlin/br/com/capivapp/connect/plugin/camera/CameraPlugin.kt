package br.com.capivapp.connect.plugin.camera

import android.Manifest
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.put

/** Pedido de câmera vindo do PC. */
data class CameraRequest(val deviceId: String, val deviceName: String, val front: Boolean, val width: Int, val height: Int, val fps: Int)

/**
 * Câmera do celular como webcam do PC. O Android só libera a câmera com o app à vista: o pedido
 * do PC vira uma notificação, o usuário toca e a transmissão começa num serviço de câmera.
 */
class CameraPlugin(private val context: Context) : Plugin() {
    override val key = "camera"
    override val titleRes = R.string.plugin_camera
    override val descriptionRes = R.string.plugin_camera_description
    override val enabledByDefault = true
    override val permissions = listOf(Manifest.permission.CAMERA)
    override val outgoingTypes = setOf(PacketTypes.ELO_CAMERA)
    override val handlers = mapOf(PacketTypes.ELO_CAMERA_REQUEST to PacketHandler { device, packet, _ -> onRequest(device, packet) })

    private val _pending = MutableStateFlow<CameraRequest?>(null)

    /** Pedido aguardando o usuário abrir a tela da câmera. */
    val pending: StateFlow<CameraRequest?> = _pending.asStateFlow()

    override fun onDisconnected(device: Device) {
        if (_pending.value?.deviceId == device.id) _pending.value = null
        if (CameraStreamService.activeDevice == device.id) CameraStreamService.stop(context)
    }

    private fun onRequest(device: Device, packet: Packet) {
        if (packet.bool("stop") == true) {
            _pending.value = null
            Notifier.cancel(context, NOTIFICATION_ID)
            CameraStreamService.stop(context)
            return
        }
        if (packet.bool("start") != true) return
        val request = CameraRequest(
            deviceId = device.id,
            deviceName = device.name,
            front = packet.string("facing") == "front",
            width = packet.int("width")?.coerceIn(160, 3840) ?: DEFAULT_WIDTH,
            height = packet.int("height")?.coerceIn(120, 2160) ?: DEFAULT_HEIGHT,
            fps = packet.int("fps")?.coerceIn(5, 60) ?: DEFAULT_FPS,
        )
        _pending.value = request
        showRequest(request)
    }

    private fun showRequest(request: CameraRequest) {
        val open = Notifier.activityIntent(context, NOTIFICATION_ID, Intent(context, CameraActivity::class.java))
        val notification = Notification.Builder(context, NotificationChannels.REQUESTS)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(context.getString(R.string.camera_request_title, request.deviceName))
            .setContentText(context.getString(R.string.camera_request_text))
            .setCategory(Notification.CATEGORY_CALL)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setAutoCancel(true)
            .setTimeoutAfter(REQUEST_TIMEOUT_MS)
            .build()
        Notifier.show(context, NOTIFICATION_ID, notification)
    }

    fun consumePending(): CameraRequest? {
        Notifier.cancel(context, NOTIFICATION_ID)
        return _pending.value.also { _pending.value = null }
    }

    fun sendStopped(deviceId: String) {
        Elo.registry.find(deviceId)?.send(Packet.create(PacketTypes.ELO_CAMERA) { put("streaming", false) })
    }

    private companion object {
        const val NOTIFICATION_ID = 9
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 720
        const val DEFAULT_FPS = 30
        const val REQUEST_TIMEOUT_MS = 60_000L
    }
}
