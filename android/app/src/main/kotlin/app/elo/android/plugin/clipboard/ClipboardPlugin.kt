package app.elo.android.plugin.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import app.elo.android.R
import app.elo.android.device.Device
import app.elo.android.plugin.PacketHandler
import app.elo.android.plugin.Plugin
import app.elo.android.plugin.sendToAll
import app.elo.protocol.Packet
import app.elo.protocol.PacketTypes
import kotlinx.serialization.json.put

/**
 * Área de transferência universal. O Android 10+ só deixa ler a área de transferência com o app
 * em primeiro plano: o envio sai pelo botão, pelo bloco das Configurações Rápidas ou quando o
 * app está aberto. Receber funciona em segundo plano.
 */
class ClipboardPlugin(private val context: Context) : Plugin() {
    override val key = "clipboard"
    override val titleRes = R.string.plugin_clipboard
    override val descriptionRes = R.string.plugin_clipboard_description
    override val outgoingTypes = setOf(PacketTypes.CLIPBOARD, PacketTypes.CLIPBOARD_CONNECT)
    override val handlers = mapOf(
        PacketTypes.CLIPBOARD to PacketHandler { _, packet, _ -> onRemoteContent(packet.string("content"), now()) },
        PacketTypes.CLIPBOARD_CONNECT to PacketHandler { _, packet, _ -> onRemoteConnect(packet) },
    )

    private val main = Handler(Looper.getMainLooper())
    private val clipboard: ClipboardManager
        get() = context.getSystemService(ClipboardManager::class.java)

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
        val content = lastContent ?: return
        device.send(
            Packet.create(PacketTypes.CLIPBOARD_CONNECT) {
                put("content", content)
                put("timestamp", lastTimestamp)
            },
        )
    }

    /** Lê a área de transferência e envia; só funciona com o app em foco. Devolve se havia texto. */
    fun readAndSend(force: Boolean): Boolean {
        val text = readClipboard() ?: return false
        sendContent(text, force)
        return true
    }

    private fun sendContent(text: String, force: Boolean) {
        if (!force && text == lastContent) return
        lastContent = text
        lastTimestamp = now()
        sendToAll(Packet.create(PacketTypes.CLIPBOARD) { put("content", text) })
    }

    private fun readClipboard(): String? = runCatching {
        clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
    }.getOrNull()?.takeIf { it.isNotEmpty() }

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

    private fun now() = System.currentTimeMillis()
}
