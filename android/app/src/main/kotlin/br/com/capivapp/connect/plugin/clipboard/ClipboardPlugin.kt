package br.com.capivapp.connect.plugin.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.FileProvider
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.IncomingPayload
import br.com.capivapp.connect.link.OutgoingPayload
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.plugin.devicesAccepting
import br.com.capivapp.connect.plugin.sendToAll
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put
import java.io.File

/** Arquivo lido da área de transferência, pronto para enviar. */
private data class ClipFile(val uri: Uri, val name: String, val mime: String, val size: Long)

/**
 * Área de transferência universal: texto (`kdeconnect.clipboard`) e arquivos e imagens
 * (`kdeconnect.elo.clipboard.file`). O Android 10+ só deixa ler a área de transferência com o app
 * em primeiro plano: o envio sai pelo botão, pelo bloco das Configurações Rápidas, pelo "Copiar no
 * computador" do menu de compartilhar ou quando o app está aberto. Receber funciona em segundo plano.
 */
class ClipboardPlugin(private val context: Context) : Plugin() {
    override val key = "clipboard"
    override val titleRes = R.string.plugin_clipboard
    override val descriptionRes = R.string.plugin_clipboard_description
    override val outgoingTypes = setOf(PacketTypes.CLIPBOARD, PacketTypes.CLIPBOARD_CONNECT, PacketTypes.ELO_CLIPBOARD_FILE)
    override val handlers = mapOf(
        PacketTypes.CLIPBOARD to PacketHandler { _, packet, _ -> onRemoteContent(packet.string("content"), now()) },
        PacketTypes.CLIPBOARD_CONNECT to PacketHandler { _, packet, _ -> onRemoteConnect(packet) },
        PacketTypes.ELO_CLIPBOARD_FILE to PacketHandler { _, packet, payload -> payload?.let { onRemoteFile(packet, it) } },
    )

    private val main = Handler(Looper.getMainLooper())
    private val clipboard: ClipboardManager
        get() = context.getSystemService(ClipboardManager::class.java)
    private val authority = "${context.packageName}.clipboard"

    @Volatile private var lastContent: String? = null
    @Volatile private var lastTimestamp: Long = 0

    private val listener = ClipboardManager.OnPrimaryClipChangedListener { readAndSend(force = false) }

    override fun onStart(context: Context) {
        main.post { clipboard.addPrimaryClipChangedListener(listener) }
    }

    override fun onStop(context: Context) {
        main.post { clipboard.removePrimaryClipChangedListener(listener) }
    }

    override fun onConnected(device: Device) {
        val content = lastContent?.takeUnless { it.startsWith(FILE_MARK) } ?: return
        device.send(
            Packet.create(PacketTypes.CLIPBOARD_CONNECT) {
                put("content", content)
                put("timestamp", lastTimestamp)
            },
        )
    }

    /** Lê a área de transferência e envia (arquivo ou texto); só funciona com o app em foco. */
    fun readAndSend(force: Boolean): Boolean {
        val item = runCatching { clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0) }.getOrNull() ?: return false
        val uri = item.uri
        if (uri != null) return sendUri(uri, force)
        val text = runCatching { item.coerceToText(context)?.toString() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return false
        sendContent(text, force)
        return true
    }

    /** "Copiar no computador" com texto: vai mesmo se for igual ao último. */
    fun sendText(text: String): Boolean {
        sendContent(text, force = true)
        return devicesAccepting(PacketTypes.CLIPBOARD).isNotEmpty()
    }

    /** "Copiar no computador": manda um arquivo direto para a área de transferência do PC. */
    fun sendUri(uri: Uri, force: Boolean = true): Boolean {
        if (uri.authority == authority) return false
        val file = describe(uri) ?: return false
        if (file.size > MAX_FILE_BYTES) return false
        val mark = "$FILE_MARK${file.name}:${file.size}"
        if (!force && mark == lastContent) return false
        lastContent = mark
        lastTimestamp = now()
        val targets = devicesAccepting(PacketTypes.ELO_CLIPBOARD_FILE)
        targets.forEach { device -> sendFile(device, file) }
        return targets.isNotEmpty()
    }

    private fun sendFile(device: Device, file: ClipFile) {
        val packet = Packet.create(PacketTypes.ELO_CLIPBOARD_FILE) {
            put("filename", file.name)
            put("mime", file.mime)
        }
        val payload = OutgoingPayload(file.size) { context.contentResolver.openInputStream(file.uri) ?: error("arquivo sumiu") }
        device.sendWithPayload(packet, payload)
    }

    private fun describe(uri: Uri): ClipFile? = runCatching {
        val resolver = context.contentResolver
        val (name, size) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val name = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            val size = cursor.getLong(sizeIndex)
            name to size
        } ?: return null
        ClipFile(uri, name ?: "arquivo", resolver.getType(uri) ?: "application/octet-stream", size)
    }.getOrNull()

    private fun sendContent(text: String, force: Boolean) {
        if (!force && text == lastContent) return
        lastContent = text
        lastTimestamp = now()
        sendToAll(Packet.create(PacketTypes.CLIPBOARD) { put("content", text) })
    }

    private fun onRemoteConnect(packet: Packet) {
        val timestamp = packet.long("timestamp") ?: return
        if (timestamp <= 0 || timestamp <= lastTimestamp) return
        onRemoteContent(packet.string("content"), timestamp)
    }

    private fun onRemoteContent(content: String?, timestamp: Long) {
        if (content.isNullOrEmpty() || content == lastContent) return
        lastContent = content
        lastTimestamp = timestamp
        main.post { clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.app_name), content)) }
    }

    /**
     * Guarda o arquivo (só o último fica) e põe um `content://` na área de transferência: o app que
     * colar recebe a permissão de leitura do próprio sistema.
     */
    private fun onRemoteFile(packet: Packet, payload: IncomingPayload) {
        val name = packet.string("filename")?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "arquivo"
        val mime = packet.string("mime") ?: "application/octet-stream"
        Elo.scope.launch(Dispatchers.IO) {
            val dir = File(context.cacheDir, "clipboard").apply { deleteRecursively(); mkdirs() }
            val target = File(dir, name)
            runCatching { payload.open().use { input -> target.outputStream().use { input.copyTo(it) } } }.onFailure {
                Log.w(TAG, "arquivo da área de transferência não chegou: ${it.message}")
                return@launch
            }
            lastContent = "$FILE_MARK$name:${target.length()}"
            lastTimestamp = now()
            val uri = FileProvider.getUriForFile(context, authority, target)
            val clip = ClipData(name, arrayOf(mime), ClipData.Item(uri))
            main.post { clipboard.setPrimaryClip(clip) }
        }
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        const val TAG = "Elo/Clipboard"
        const val FILE_MARK = "elo-file:"
        const val MAX_FILE_BYTES = 50L * 1024 * 1024
    }
}
