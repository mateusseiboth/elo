package br.com.capivapp.connect.plugin.gallery

import br.com.capivapp.connect.core.runQuietly
import android.Manifest
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Log
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.OutgoingPayload
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.plugin.devicesAccepting
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.concurrent.Executors

/** Serve a galeria do celular para o PC (extensão `kdeconnect.elo.gallery.*`). */
class GalleryServerPlugin(private val context: Context) : Plugin() {
    override val key = "gallery_server"
    override val titleRes = R.string.plugin_gallery_server
    override val descriptionRes = R.string.plugin_gallery_server_description
    override val permissions = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    override val outgoingTypes = setOf(
        PacketTypes.ELO_GALLERY_ALBUMS,
        PacketTypes.ELO_GALLERY_ITEMS,
        PacketTypes.ELO_GALLERY_THUMBNAIL,
        PacketTypes.ELO_GALLERY_FILE,
        PacketTypes.ELO_GALLERY_CHANGED,
    )
    override val handlers = mapOf(PacketTypes.ELO_GALLERY_REQUEST to PacketHandler { device, packet, _ -> background { onRequest(device, packet) } })

    private val store = GalleryStore(context)
    private val worker = Executors.newFixedThreadPool(2) { Thread(it, "elo-gallery").apply { isDaemon = true } }
    private val observerThread = HandlerThread("elo-gallery-observer").apply { start() }
    private val observerHandler = Handler(observerThread.looper)
    @Volatile private var lastAddedCheck = System.currentTimeMillis() / 1000

    /** Cada pedido tem um campo que o identifica; a ordem resolve o caso de vir mais de um. */
    private val requests: List<Pair<String, (Device, Packet) -> Unit>> = listOf(
        "requestAlbums" to { device, _ -> sendAlbums(device) },
        "requestItems" to { device, packet -> sendItems(device, packet) },
        "requestThumbnail" to { device, packet -> sendThumbnail(device, packet) },
        "requestFile" to { device, packet -> sendFile(device, packet) },
    )

    private val observer = object : ContentObserver(observerHandler) {
        override fun onChange(selfChange: Boolean) {
            observerHandler.removeCallbacks(announce)
            observerHandler.postDelayed(announce, DEBOUNCE_MS)
        }
    }
    private val announce = Runnable { background { announceNewItems() } }

    override fun onStart(context: Context) {
        lastAddedCheck = System.currentTimeMillis() / 1000
        listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).forEach { uri ->
            runQuietly { context.contentResolver.registerContentObserver(uri, true, observer) }
        }
    }

    override fun onStop(context: Context) {
        context.contentResolver.unregisterContentObserver(observer)
    }

    private fun background(task: () -> Unit) {
        worker.execute { runCatching(task).onFailure { Log.w(TAG, "pedido da galeria falhou", it) } }
    }

    private fun onRequest(device: Device, packet: Packet) {
        requests.firstOrNull { (field, _) -> packet.has(field) }?.second?.invoke(device, packet)
    }

    private fun sendAlbums(device: Device) {
        val albums = store.findAlbums()
        device.send(
            Packet.create(PacketTypes.ELO_GALLERY_ALBUMS) {
                putJsonArray("albums") {
                    albums.forEach { album ->
                        addJsonObject {
                            put("id", album.id)
                            put("name", album.name)
                            put("count", album.count)
                            album.coverItemId?.let { put("coverItemId", it) }
                        }
                    }
                }
            },
        )
    }

    private fun sendItems(device: Device, packet: Packet) {
        val album = packet.string("album")
        val limit = (packet.int("limit") ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val page = store.findItems(album, packet.long("before"), limit)
        device.send(
            Packet.create(PacketTypes.ELO_GALLERY_ITEMS) {
                album?.let { put("album", it) }
                put("hasMore", page.hasMore)
                putJsonArray("items") { page.items.forEach { item -> addJsonObject { putItem(item) } } }
            },
        )
    }

    private fun JsonObjectBuilder.putItem(item: GalleryItem) {
        put("id", item.id)
        put("filename", item.filename)
        put("mime", item.mime)
        put("takenAt", item.takenAt)
        put("size", item.size)
        put("width", item.width)
        put("height", item.height)
        item.durationMs?.let { put("durationMs", it) }
    }

    private fun sendThumbnail(device: Device, packet: Packet) {
        val itemId = packet.string("requestThumbnail") ?: return
        val size = (packet.int("size") ?: DEFAULT_THUMBNAIL).coerceIn(32, MAX_THUMBNAIL)
        val item = itemId.toLongOrNull()?.let { store.findItem(it) }
        val bytes = item?.let { runCatching { store.readThumbnail(it, size) }.getOrNull() }
        val reply = Packet.create(PacketTypes.ELO_GALLERY_THUMBNAIL) {
            put("itemId", itemId)
            put("size", size)
            // Sem miniatura: responde mesmo assim, sem payload, para o pedido não ficar pendurado.
            if (bytes == null) put("missing", true)
        }
        if (bytes == null) {
            device.send(reply)
            return
        }
        device.sendWithPayload(reply, OutgoingPayload(bytes.size.toLong()) { bytes.inputStream() })
    }

    private fun sendFile(device: Device, packet: Packet) {
        val itemId = packet.string("requestFile") ?: return
        val item = itemId.toLongOrNull()?.let { store.findItem(it) } ?: return
        val reply = Packet.create(PacketTypes.ELO_GALLERY_FILE) {
            put("itemId", itemId)
            put("filename", item.filename)
            put("mime", item.mime)
        }
        device.sendWithPayload(reply, OutgoingPayload(item.size) { store.openFile(item) ?: error("arquivo sumiu") })
    }

    /** Foto nova (a que acabou de ser tirada): avisa o PC. */
    private fun announceNewItems() {
        val since = lastAddedCheck
        lastAddedCheck = System.currentTimeMillis() / 1000
        val added = store.findAddedSince(since - 1)
        if (added.isEmpty()) return
        val packet = Packet.create(PacketTypes.ELO_GALLERY_CHANGED) { putJsonArray("itemIds") { added.forEach { add(it.toString()) } } }
        devicesAccepting(PacketTypes.ELO_GALLERY_CHANGED).forEach { it.send(packet) }
    }

    private companion object {
        const val TAG = "Elo/GalleryServer"
        const val DEFAULT_LIMIT = 60
        const val MAX_LIMIT = 500
        const val DEFAULT_THUMBNAIL = 256
        const val MAX_THUMBNAIL = 1024
        const val DEBOUNCE_MS = 1_500L
    }
}
