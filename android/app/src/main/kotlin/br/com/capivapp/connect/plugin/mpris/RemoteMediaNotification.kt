package br.com.capivapp.connect.plugin.mpris

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.ui.MainActivity
import java.util.concurrent.ConcurrentHashMap

/**
 * Notificação de mídia (com sessão, para a tela de bloqueio e fones) do player ativo de cada PC.
 */
class RemoteMediaNotification(private val context: Context, private val plugin: MprisRemotePlugin) {
    private val sessions = ConcurrentHashMap<String, MediaSession>()

    fun update(device: Device, player: RemotePlayer?) {
        if (player == null || player.title.isEmpty()) {
            hide(device.id)
            return
        }
        val session = sessions.getOrPut(device.id) { createSession(device.id) }
        session.setMetadata(buildMetadata(player))
        session.setPlaybackState(buildState(player))
        session.isActive = true
        Notifier.show(context, TAG, device.id.hashCode(), buildNotification(device, player, session))
    }

    private fun hide(deviceId: String) {
        Notifier.cancel(context, TAG, deviceId.hashCode())
        sessions.remove(deviceId)?.release()
    }

    private fun createSession(deviceId: String) = MediaSession(context, "elo-$deviceId").apply {
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() = send(deviceId, "Play")
            override fun onPause() = send(deviceId, "Pause")
            override fun onSkipToNext() = send(deviceId, "Next")
            override fun onSkipToPrevious() = send(deviceId, "Previous")
            override fun onStop() = send(deviceId, "Stop")
            override fun onSeekTo(pos: Long) {
                val player = plugin.media[deviceId]?.active ?: return
                plugin.seekTo(deviceId, player.name, pos)
            }
        })
    }

    private fun send(deviceId: String, action: String) {
        val player = plugin.media[deviceId]?.active ?: return
        plugin.sendAction(deviceId, player.name, action)
    }

    private fun buildMetadata(player: RemotePlayer): MediaMetadata = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, player.title)
        .putString(MediaMetadata.METADATA_KEY_ARTIST, player.artist)
        .putString(MediaMetadata.METADATA_KEY_ALBUM, player.album)
        .putLong(MediaMetadata.METADATA_KEY_DURATION, player.length)
        .apply { player.albumArt?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
        .build()

    private fun buildState(player: RemotePlayer): PlaybackState {
        val state = if (player.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val seek = if (player.canSeek) PlaybackState.ACTION_SEEK_TO else 0L
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or seek
        return PlaybackState.Builder()
            .setState(state, player.currentPosition(), if (player.isPlaying) 1f else 0f)
            .setActions(actions)
            .build()
    }

    private fun buildNotification(device: Device, player: RemotePlayer, session: MediaSession): Notification {
        val requestCode = device.id.hashCode()
        val playPause = if (player.isPlaying) R.drawable.ic_pause to R.string.media_pause else R.drawable.ic_play to R.string.media_play
        return Notification.Builder(context, NotificationChannels.MEDIA)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(player.title)
            .setContentText(listOf(player.artist, device.name).filter { it.isNotEmpty() }.joinToString(" · "))
            .setLargeIcon(player.albumArt)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setContentIntent(Notifier.activityIntent(context, requestCode, MainActivity.openMedia(context, device.id)))
            .addAction(action(R.drawable.ic_previous, R.string.media_previous, device.id, "Previous", requestCode + 1))
            .addAction(action(playPause.first, playPause.second, device.id, "PlayPause", requestCode + 2))
            .addAction(action(R.drawable.ic_next, R.string.media_next, device.id, "Next", requestCode + 3))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun action(icon: Int, label: Int, deviceId: String, command: String, requestCode: Int): Notification.Action {
        val intent = Intent(context, RemoteMediaActionReceiver::class.java)
            .putExtra(RemoteMediaActionReceiver.EXTRA_DEVICE, deviceId)
            .putExtra(RemoteMediaActionReceiver.EXTRA_ACTION, command)
        val pending = Notifier.broadcastIntent(context, requestCode, intent)
        return Notification.Action.Builder(Icon.createWithResource(context, icon), context.getString(label), pending).build()
    }

    private companion object {
        const val TAG = "media"
    }
}

class RemoteMediaActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val deviceId = intent.getStringExtra(EXTRA_DEVICE) ?: return
        val action = intent.getStringExtra(EXTRA_ACTION) ?: return
        val plugin = Elo.plugins.get<MprisRemotePlugin>()
        val player = plugin.media[deviceId]?.active ?: return
        plugin.sendAction(deviceId, player.name, action)
    }

    companion object {
        const val EXTRA_DEVICE = "device"
        const val EXTRA_ACTION = "action"
    }
}
