package br.com.capivapp.connect.plugin.mpris

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.IncomingPayload
import br.com.capivapp.connect.plugin.DeviceStates
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put

/** Estado de um player do PC. `pos` vale para o instante `updatedAt` (relógio monotônico). */
data class RemotePlayer(
    val name: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val isPlaying: Boolean = false,
    val position: Long = 0,
    val length: Long = 0,
    val volume: Int = 100,
    val canPlay: Boolean = true,
    val canPause: Boolean = true,
    val canGoNext: Boolean = true,
    val canGoPrevious: Boolean = true,
    val canSeek: Boolean = false,
    val albumArtUrl: String = "",
    val albumArt: Bitmap? = null,
    val updatedAt: Long = SystemClock.elapsedRealtime(),
) {
    /** Posição estimada agora, andando junto quando está tocando. */
    fun currentPosition(): Long {
        if (!isPlaying) return position
        val elapsed = SystemClock.elapsedRealtime() - updatedAt
        return (position + elapsed).coerceAtMost(length.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }
}

data class RemoteMedia(val players: Map<String, RemotePlayer> = emptyMap(), val supportsAlbumArt: Boolean = false) {
    /** O que está tocando ou, se nada toca, o primeiro com título. */
    val active: RemotePlayer?
        get() = players.values.firstOrNull { it.isPlaying } ?: players.values.firstOrNull { it.title.isNotEmpty() } ?: players.values.firstOrNull()
}

/** Controla os players de mídia do PC, com tela e notificação de mídia. */
class MprisRemotePlugin(context: Context) : Plugin() {
    override val key = "mpris_remote"
    override val titleRes = R.string.plugin_mpris_remote
    override val descriptionRes = R.string.plugin_mpris_remote_description
    override val outgoingTypes = setOf(PacketTypes.MPRIS_REQUEST)
    override val handlers = mapOf(PacketTypes.MPRIS to PacketHandler(::onMpris))

    val media = DeviceStates<RemoteMedia>()
    private val notification = RemoteMediaNotification(context, this)

    override fun onConnected(device: Device) {
        device.send(Packet.create(PacketTypes.MPRIS_REQUEST) { put("requestPlayerList", true) })
    }

    override fun onDisconnected(device: Device) {
        media.remove(device.id)
        notification.update(device, null)
    }

    private fun onMpris(device: Device, packet: Packet, payload: IncomingPayload?) {
        if (packet.has("playerList")) {
            onPlayerList(device, packet)
            return
        }
        val name = packet.string("player") ?: return
        if (packet.bool("transferringAlbumArt") == true && payload != null) {
            receiveAlbumArt(device, name, packet.string("albumArtUrl").orEmpty(), payload)
            return
        }
        val before = media[device.id]?.players?.get(name)
        media.update(device.id, ::RemoteMedia) { current ->
            val player = merge(current.players[name] ?: RemotePlayer(name), packet)
            current.copy(players = current.players + (name to player))
        }
        val after = media[device.id]?.players?.get(name)
        if (after != null && after.albumArtUrl != before?.albumArtUrl) requestAlbumArt(device, after)
        notification.update(device, media[device.id]?.active)
    }

    private fun onPlayerList(device: Device, packet: Packet) {
        val names = packet.strings("playerList")
        media.update(device.id, ::RemoteMedia) { current ->
            current.copy(
                players = names.associateWith { current.players[it] ?: RemotePlayer(it) },
                supportsAlbumArt = packet.bool("supportAlbumArtPayload") ?: current.supportsAlbumArt,
            )
        }
        names.forEach { name ->
            device.send(
                Packet.create(PacketTypes.MPRIS_REQUEST) {
                    put("player", name)
                    put("requestNowPlaying", true)
                    put("requestVolume", true)
                },
            )
        }
        notification.update(device, media[device.id]?.active)
    }

    /** Pacotes de status podem ser parciais: só muda o que veio. */
    private fun merge(player: RemotePlayer, packet: Packet): RemotePlayer {
        val newUrl = packet.string("albumArtUrl")
        return player.copy(
            title = packet.string("title") ?: player.title,
            artist = packet.string("artist") ?: player.artist,
            album = packet.string("album") ?: player.album,
            isPlaying = packet.bool("isPlaying") ?: player.isPlaying,
            position = packet.long("pos") ?: player.currentPosition(),
            length = packet.long("length") ?: player.length,
            volume = packet.int("volume") ?: player.volume,
            canPlay = packet.bool("canPlay") ?: player.canPlay,
            canPause = packet.bool("canPause") ?: player.canPause,
            canGoNext = packet.bool("canGoNext") ?: player.canGoNext,
            canGoPrevious = packet.bool("canGoPrevious") ?: player.canGoPrevious,
            canSeek = packet.bool("canSeek") ?: player.canSeek,
            albumArtUrl = newUrl ?: player.albumArtUrl,
            albumArt = if (newUrl != null && newUrl != player.albumArtUrl) null else player.albumArt,
            updatedAt = SystemClock.elapsedRealtime(),
        )
    }

    private fun requestAlbumArt(device: Device, player: RemotePlayer) {
        val url = player.albumArtUrl
        if (url.isEmpty()) return
        if (media[device.id]?.supportsAlbumArt != true) return
        device.send(
            Packet.create(PacketTypes.MPRIS_REQUEST) {
                put("player", player.name)
                put("albumArtUrl", url)
            },
        )
    }

    private fun receiveAlbumArt(device: Device, name: String, url: String, payload: IncomingPayload) {
        Elo.scope.launch {
            val bytes = runCatching { payload.readBytes() }.getOrNull() ?: return@launch
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@launch
            media.update(device.id, ::RemoteMedia) { current ->
                val player = current.players[name]?.takeIf { it.albumArtUrl == url } ?: return@update current
                current.copy(players = current.players + (name to player.copy(albumArt = bitmap)))
            }
            notification.update(device, media[device.id]?.active)
        }
    }

    fun sendAction(deviceId: String, player: String, action: String) = request(deviceId, player) { put("action", action) }

    fun seekTo(deviceId: String, player: String, positionMs: Long) = request(deviceId, player) { put("SetPosition", positionMs) }

    fun setVolume(deviceId: String, player: String, volume: Int) = request(deviceId, player) { put("setVolume", volume) }

    private fun request(deviceId: String, player: String, body: JsonObjectBuilder.() -> Unit) {
        Elo.registry.find(deviceId)?.send(
            Packet.create(PacketTypes.MPRIS_REQUEST) {
                put("player", player)
                body()
            },
        )
    }
}
