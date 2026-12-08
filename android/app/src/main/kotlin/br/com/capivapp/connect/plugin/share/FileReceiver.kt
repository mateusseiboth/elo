package br.com.capivapp.connect.plugin.share

import br.com.capivapp.connect.core.runQuietly
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.net.Uri
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.Downloads
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.IncomingPayload
import br.com.capivapp.connect.protocol.Packet
import java.util.concurrent.ConcurrentHashMap

/** Lote de arquivos recebido de um aparelho, para uma só notificação de progresso. */
private data class ReceiveBatch(
    val notificationId: Int,
    var totalFiles: Int,
    var totalBytes: Long,
    var doneFiles: Int = 0,
    var doneBytes: Long = 0,
    var failed: Int = 0,
    var lastUri: Uri? = null,
    var lastMime: String? = null,
)

/** Recebe arquivos em Downloads/CapivaConnect, com notificação de progresso. */
class FileReceiver(private val context: Context) {
    private val batches = ConcurrentHashMap<String, ReceiveBatch>()

    fun updateTotals(device: Device, packet: Packet) {
        val batch = batchOf(device, packet)
        synchronized(batch) {
            batch.totalFiles = packet.int("numberOfFiles") ?: batch.totalFiles
            batch.totalBytes = packet.long("totalPayloadSize") ?: batch.totalBytes
        }
    }

    fun receive(device: Device, packet: Packet, payload: IncomingPayload) {
        val batch = batchOf(device, packet)
        val filename = packet.string("filename")?.substringAfterLast('/')?.ifBlank { null } ?: "arquivo"
        val mime = Downloads.mimeOf(filename)
        var lastReport = 0L
        val uri = runCatching {
            payload.open().use { input ->
                Downloads.save(context, filename, input) { read ->
                    synchronized(batch) { batch.doneBytes += read }
                    lastReport = reportProgress(device, batch, lastReport)
                }
            }
        }.getOrNull()
        finishFile(device, batch, uri, mime, success = uri != null)
        if (uri != null && packet.bool("open") == true) openFile(uri, mime)
    }

    private fun batchOf(device: Device, packet: Packet): ReceiveBatch = batches.getOrPut(device.id) {
        ReceiveBatch(
            notificationId = Notifier.newId(),
            totalFiles = packet.int("numberOfFiles") ?: 1,
            totalBytes = packet.long("totalPayloadSize") ?: packet.payloadSize ?: 0,
        )
    }

    private fun reportProgress(device: Device, batch: ReceiveBatch, lastReport: Long): Long {
        val now = System.currentTimeMillis()
        if (now - lastReport < PROGRESS_INTERVAL_MS) return lastReport
        val (done, total, files) = synchronized(batch) { Triple(batch.doneBytes, batch.totalBytes, batch.totalFiles) }
        val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
        val notification = Notification.Builder(context, NotificationChannels.TRANSFERS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(context.resources.getQuantityString(R.plurals.share_receiving, files, files, device.name))
            .setProgress(100, percent, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        Notifier.show(context, batch.notificationId, notification)
        return now
    }

    private fun finishFile(device: Device, batch: ReceiveBatch, uri: Uri?, mime: String, success: Boolean) {
        val finished = synchronized(batch) {
            batch.doneFiles += 1
            if (!success) batch.failed += 1
            uri?.let {
                batch.lastUri = it
                batch.lastMime = mime
            }
            batch.doneFiles >= batch.totalFiles
        }
        if (!finished) return
        batches.remove(device.id, batch)
        showDone(device, batch)
    }

    private fun showDone(device: Device, batch: ReceiveBatch) {
        val received = batch.doneFiles - batch.failed
        val title = if (batch.failed > 0) context.getString(R.string.share_failed, device.name)
        else context.resources.getQuantityString(R.plurals.share_received, received, received, device.name)
        val builder = Notification.Builder(context, NotificationChannels.TRANSFERS)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.share_saved_in))
            .setAutoCancel(true)
        val uri = batch.lastUri
        if (uri != null && received == 1) builder.setContentIntent(Notifier.activityIntent(context, batch.notificationId, Downloads.viewIntent(uri, batch.lastMime)))
        if (uri != null && received > 1) builder.setContentIntent(Notifier.activityIntent(context, batch.notificationId, Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)))
        Notifier.show(context, batch.notificationId, builder.build())
    }

    private fun openFile(uri: Uri, mime: String) {
        runQuietly { context.startActivity(Downloads.viewIntent(uri, mime)) }
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 500L
    }
}
