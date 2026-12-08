package br.com.capivapp.connect.plugin.findmyphone

import br.com.capivapp.connect.core.runQuietly
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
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

/** Toca alto até alguém tocar em parar. O mesmo pacote enviado ao PC faz o PC tocar. */
class FindMyPhonePlugin(private val context: Context) : Plugin() {
    override val key = "findmyphone"
    override val titleRes = R.string.plugin_findmyphone
    override val descriptionRes = R.string.plugin_findmyphone_description
    override val outgoingTypes = setOf(PacketTypes.FIND_MY_PHONE)
    override val handlers = mapOf(PacketTypes.FIND_MY_PHONE to PacketHandler { device, _, _ -> toggle(device) })

    private var player: MediaPlayer? = null
    private var previousVolume: Int? = null

    private val _ringing = MutableStateFlow(false)
    val ringing: StateFlow<Boolean> = _ringing.asStateFlow()

    /** Por convenção, um segundo pedido cancela o primeiro. */
    @Synchronized
    private fun toggle(device: Device) {
        if (player != null) {
            stop()
            return
        }
        start(device)
    }

    @Synchronized
    private fun start(device: Device) {
        val audio = context.getSystemService(AudioManager::class.java)
        previousVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
        }.getOrNull()
        _ringing.value = true
        showNotification(device)
    }

    @Synchronized
    fun stop() {
        player?.let { current ->
            runQuietly {
                current.stop()
                current.release()
            }
        }
        player = null
        previousVolume?.let { context.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, it, 0) }
        previousVolume = null
        _ringing.value = false
        Notifier.cancel(context, NOTIFICATION_ID)
    }

    private fun showNotification(device: Device) {
        val open = Notifier.activityIntent(context, NOTIFICATION_ID, Intent(context, FindMyPhoneActivity::class.java))
        val notification = Notification.Builder(context, NotificationChannels.FIND_MY_PHONE)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(context.getString(R.string.findmyphone_title))
            .setContentText(context.getString(R.string.findmyphone_text, device.name))
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setFullScreenIntent(open, true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.action_stop), open).build())
            .build()
        Notifier.show(context, NOTIFICATION_ID, notification)
    }

    /** Faz o PC tocar. */
    fun ringRemote(deviceId: String) {
        Elo.registry.find(deviceId)?.send(Packet.create(PacketTypes.FIND_MY_PHONE))
    }

    private companion object {
        const val NOTIFICATION_ID = 7
    }
}
