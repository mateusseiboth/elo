package br.com.capivapp.connect.plugin.share

import android.app.Notification
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.OutgoingPayload
import br.com.capivapp.connect.link.PayloadListener
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put
import java.io.InputStream

/** Arquivo pronto para enviar: o fluxo já aberto, enquanto ainda temos permissão de leitura. */
private class PendingFile(val name: String, val size: Long, val lastModified: Long?, val input: InputStream)

/** Envia arquivos um por vez, anunciando o lote antes com `share.request.update`. */
class FileSender(private val context: Context) {
    /** Abre tudo agora: a permissão de ler o que veio do compartilhamento acaba com a tela. */
    fun send(device: Device, uris: List<Uri>) {
        val files = uris.mapNotNull(::openFile)
        if (files.isEmpty()) return
        Elo.scope.launch { upload(device, files) }
    }

    private fun openFile(uri: Uri): PendingFile? = runCatching {
        val resolver = context.contentResolver
        val (name, size) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            val name = cursor.getString(nameIndex) ?: uri.lastPathSegment ?: "arquivo"
            val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
            name to size
        } ?: ((uri.lastPathSegment ?: "arquivo") to -1L)
        val input = resolver.openInputStream(uri) ?: return null
        PendingFile(name, size, null, input)
    }.getOrNull()

    private suspend fun upload(device: Device, files: List<PendingFile>) {
        val total = files.sumOf { it.size.coerceAtLeast(0) }
        val notificationId = Notifier.newId()
        device.send(
            Packet.create(PacketTypes.SHARE_REQUEST_UPDATE) {
                put("numberOfFiles", files.size)
                put("totalPayloadSize", total)
            },
        )
        var sentBefore = 0L
        var failures = 0
        files.forEachIndexed { index, file ->
            val ok = uploadOne(device, file, files.size, total) { sent ->
                showProgress(notificationId, device, index + 1, files.size, sentBefore + sent, total)
            }
            sentBefore += file.size.coerceAtLeast(0)
            if (!ok) failures += 1
        }
        showDone(notificationId, device, files.size - failures, failures)
    }

    private suspend fun uploadOne(device: Device, file: PendingFile, count: Int, total: Long, onProgress: (Long) -> Unit): Boolean {
        val done = CompletableDeferred<Boolean>()
        val packet = Packet.create(PacketTypes.SHARE_REQUEST) {
            put("filename", file.name)
            file.lastModified?.let { put("lastModified", it) }
            put("open", false)
            put("numberOfFiles", count)
            put("totalPayloadSize", total)
        }
        val listener = object : PayloadListener {
            override fun onProgress(sent: Long, total: Long) = onProgress(sent)
            override fun onFinished() {
                done.complete(true)
            }
            override fun onFailed(error: Throwable) {
                done.complete(false)
            }
        }
        if (!device.sendWithPayload(packet, OutgoingPayload(file.size) { file.input }, listener)) {
            file.input.close()
            return false
        }
        return done.await()
    }

    private fun showProgress(id: Int, device: Device, index: Int, count: Int, sent: Long, total: Long) {
        val percent = if (total > 0) (sent * 100 / total).toInt().coerceIn(0, 100) else 0
        val notification = Notification.Builder(context, NotificationChannels.TRANSFERS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(context.getString(R.string.share_sending, index, count, device.name))
            .setProgress(100, percent, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        Notifier.show(context, id, notification)
    }

    private fun showDone(id: Int, device: Device, sent: Int, failures: Int) {
        val title = if (failures > 0) context.getString(R.string.share_send_failed, device.name)
        else context.resources.getQuantityString(R.plurals.share_sent, sent, sent, device.name)
        val notification = Notification.Builder(context, NotificationChannels.TRANSFERS)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(title)
            .setAutoCancel(true)
            .build()
        Notifier.show(context, id, notification)
    }
}
