package br.com.capivapp.connect.plugin.gallery

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.Downloads
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.IncomingPayload
import br.com.capivapp.connect.plugin.DeviceStates
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import br.com.capivapp.connect.protocol.long
import br.com.capivapp.connect.protocol.string
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** O que a tela da galeria do PC mostra. */
data class RemoteGallery(
    val albums: List<GalleryAlbum> = emptyList(),
    val album: String? = null,
    val items: List<GalleryItem> = emptyList(),
    val hasMore: Boolean = true,
    val isLoading: Boolean = false,
)

/** Navega na galeria do PC: álbuns, grade de miniaturas e baixar. */
class GalleryBrowserPlugin(private val context: Context) : Plugin() {
    override val key = "gallery_browser"
    override val titleRes = R.string.plugin_gallery_browser
    override val descriptionRes = R.string.plugin_gallery_browser_description
    override val outgoingTypes = setOf(PacketTypes.ELO_GALLERY_REQUEST)
    override val handlers = mapOf(
        PacketTypes.ELO_GALLERY_ALBUMS to PacketHandler { device, packet, _ -> onAlbums(device, packet) },
        PacketTypes.ELO_GALLERY_ITEMS to PacketHandler { device, packet, _ -> onItems(device, packet) },
        PacketTypes.ELO_GALLERY_THUMBNAIL to PacketHandler(::onThumbnail),
        PacketTypes.ELO_GALLERY_FILE to PacketHandler(::onFile),
        PacketTypes.ELO_GALLERY_CHANGED to PacketHandler { device, _, _ -> onChanged(device) },
    )

    val galleries = DeviceStates<RemoteGallery>()

    /** Miniaturas em memória; a versão muda a cada miniatura nova para a tela redesenhar. */
    private val thumbnails = object : LruCache<String, Bitmap>(THUMBNAIL_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private val pendingThumbnails = ConcurrentHashMap.newKeySet<String>()
    private val missingThumbnails = ConcurrentHashMap.newKeySet<String>()
    private val _thumbnailVersion = MutableStateFlow(0)
    val thumbnailVersion: StateFlow<Int> = _thumbnailVersion.asStateFlow()

    override fun onDisconnected(device: Device) = galleries.remove(device.id)

    fun open(deviceId: String, album: String?) {
        galleries.update(deviceId, ::RemoteGallery) { it.copy(album = album, items = emptyList(), hasMore = true) }
        request(deviceId) { put("requestAlbums", true) }
        loadMore(deviceId)
    }

    fun loadMore(deviceId: String) {
        val state = galleries[deviceId] ?: RemoteGallery()
        if (state.isLoading || !state.hasMore) return
        galleries[deviceId] = state.copy(isLoading = true)
        request(deviceId) {
            put("requestItems", true)
            state.album?.let { put("album", it) }
            state.items.lastOrNull()?.let { put("before", it.takenAt) }
            put("limit", PAGE_SIZE)
        }
    }

    fun thumbnail(deviceId: String, itemId: String): Bitmap? {
        val key = "$deviceId|$itemId"
        thumbnails.get(key)?.let { return it }
        if (key in missingThumbnails) return null
        if (pendingThumbnails.add(key)) {
            request(deviceId) {
                put("requestThumbnail", itemId)
                put("size", THUMBNAIL_SIZE)
            }
        }
        return null
    }

    fun download(deviceId: String, itemId: String) = request(deviceId) { put("requestFile", itemId) }

    private fun request(deviceId: String, body: JsonObjectBuilder.() -> Unit) {
        Elo.registry.find(deviceId)?.send(Packet.create(PacketTypes.ELO_GALLERY_REQUEST, body))
    }

    private fun onAlbums(device: Device, packet: Packet) {
        val albums = packet.objects("albums").mapNotNull(::toAlbum)
        galleries.update(device.id, ::RemoteGallery) { it.copy(albums = albums) }
    }

    private fun onItems(device: Device, packet: Packet) {
        val items = packet.objects("items").mapNotNull(::toItem)
        galleries.update(device.id, ::RemoteGallery) { state ->
            if (packet.string("album") != state.album) return@update state.copy(isLoading = false)
            state.copy(items = (state.items + items).distinctBy { it.id }, hasMore = packet.bool("hasMore") ?: false, isLoading = false)
        }
    }

    /** `missing: true` sem payload = o item não tem miniatura; não pedimos de novo. */
    private fun onThumbnail(device: Device, packet: Packet, payload: IncomingPayload?) {
        val itemId = packet.string("itemId") ?: return
        val key = "${device.id}|$itemId"
        if (payload == null) {
            if (packet.bool("missing") == true) missingThumbnails.add(key)
            pendingThumbnails.remove(key)
            _thumbnailVersion.update { it + 1 }
            return
        }
        Elo.scope.launch {
            val bitmap = runCatching { payload.readBytes() }.getOrNull()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            pendingThumbnails.remove(key)
            if (bitmap == null) missingThumbnails.add(key) else thumbnails.put(key, bitmap)
            _thumbnailVersion.update { it + 1 }
        }
    }

    private fun onFile(device: Device, packet: Packet, payload: IncomingPayload?) {
        val source = payload ?: return
        val filename = packet.string("filename") ?: "foto"
        Elo.scope.launch {
            val uri = runCatching { source.open().use { Downloads.save(context, filename, it) } }.getOrNull()
            notifyDownload(device, filename, uri)
        }
    }

    private fun notifyDownload(device: Device, filename: String, uri: android.net.Uri?) {
        val title = if (uri != null) context.getString(R.string.gallery_downloaded, filename) else context.getString(R.string.gallery_download_failed, device.name)
        val builder = Notification.Builder(context, NotificationChannels.TRANSFERS)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setAutoCancel(true)
        uri?.let { builder.setContentIntent(Notifier.activityIntent(context, Notifier.newId(), Downloads.viewIntent(it, Downloads.mimeOf(filename)))) }
        Notifier.show(context, Notifier.newId(), builder.build())
    }

    /** Foto nova no PC: recarrega a primeira página se a galeria está aberta. */
    private fun onChanged(device: Device) {
        val state = galleries[device.id] ?: return
        galleries[device.id] = state.copy(items = emptyList(), hasMore = true, isLoading = false)
        loadMore(device.id)
    }

    private fun toAlbum(json: JsonObject): GalleryAlbum? {
        val id = json.string("id") ?: return null
        return GalleryAlbum(id, json.string("name") ?: id, json.long("count")?.toInt() ?: 0, json.string("coverItemId"))
    }

    private fun toItem(json: JsonObject): GalleryItem? {
        val id = json.string("id") ?: return null
        return GalleryItem(
            id = id,
            filename = json.string("filename") ?: id,
            mime = json.string("mime") ?: "image/jpeg",
            takenAt = json.long("takenAt") ?: 0,
            size = json.long("size") ?: 0,
            width = json.long("width")?.toInt() ?: 0,
            height = json.long("height")?.toInt() ?: 0,
            durationMs = json.long("durationMs"),
        )
    }

    private companion object {
        const val PAGE_SIZE = 60
        const val THUMBNAIL_SIZE = 256
        const val THUMBNAIL_CACHE_KB = 32 * 1024
    }
}
