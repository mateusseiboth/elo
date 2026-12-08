package br.com.capivapp.connect.plugin.sms

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ThumbnailUtils
import android.net.Uri
import android.provider.Telephony
import android.util.Base64
import android.util.Log
import android.util.Size
import androidx.core.net.toUri
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.ByteArrayOutputStream

data class SmsAttachment(val partId: Long, val mimeType: String, val thumbnail: String?, val uniqueIdentifier: String)

/** Mensagem no formato da versão 2 do protocolo de SMS. */
data class SmsMessage(
    val id: Long,
    val threadId: Long,
    val addresses: List<String>,
    val body: String,
    val date: Long,
    val type: Int,
    val read: Int,
    val subscriptionId: Int,
    val event: Int,
    val attachments: List<SmsAttachment>?,
) {
    fun toJson(): JsonObject = buildJsonObject {
        putJsonArray("addresses") { addresses.forEach { address -> addJsonObject { put("address", address) } } }
        put("body", body)
        put("date", date)
        put("type", type)
        put("read", read)
        put("thread_id", threadId)
        put("_id", id)
        put("sub_id", subscriptionId)
        put("event", event)
        attachments?.let { list ->
            putJsonArray("attachments") {
                list.forEach { attachment ->
                    addJsonObject {
                        put("part_id", attachment.partId)
                        put("mime_type", attachment.mimeType)
                        attachment.thumbnail?.let { put("encoded_thumbnail", it) }
                        put("unique_identifier", attachment.uniqueIdentifier)
                    }
                }
            }
        }
    }

    companion object {
        const val EVENT_TEXT = 0x1
        const val EVENT_MULTI_TARGET = 0x2
    }
}

/**
 * Leitura do banco de SMS e MMS do Android. O SMS guarda a data em milissegundos e o MMS em
 * segundos; tudo sai daqui em milissegundos.
 */
class SmsStore(private val context: Context) {
    private val resolver = context.contentResolver
    private val partUri: Uri = "content://mms/part".toUri()
    private val conversationsUri: Uri = "content://mms-sms/conversations?simple=true".toUri()

    /** A mensagem mais recente de cada conversa, da conversa mais nova para a mais antiga. */
    fun findConversations(): Sequence<SmsMessage> {
        // Alguns aparelhos não têm a coluna `date` nessa URI; aí a ordem fica a do sistema.
        val threads = runCatching { readThreadIds(arrayOf("_id", "date"), "date DESC") }
            .recoverCatching { readThreadIds(null, null) }
            .getOrDefault(emptyList())
        return threads.asSequence().mapNotNull { findMessages(it, Long.MAX_VALUE, 1, older = true).firstOrNull() }
    }

    private fun readThreadIds(projection: Array<String>?, sort: String?): List<Long> =
        resolver.query(conversationsUri, projection, null, null, sort)?.use { cursor ->
            val column = cursor.getColumnIndex("_id")
            generateSequence { cursor.takeIf { it.moveToNext() }?.getLong(column) }.toList()
        }.orEmpty()

    /** Mensagens de uma conversa (ou de todas, com `threadId` nulo), da mais nova para a mais antiga. */
    fun findMessages(threadId: Long?, timestamp: Long, limit: Int?, older: Boolean): List<SmsMessage> {
        val comparison = if (older) "<=" else ">="
        val threadFilter = threadId?.let { " AND thread_id = ?" }.orEmpty()
        val threadArgs = listOfNotNull(threadId?.toString())
        val sms = query(Telephony.Sms.CONTENT_URI, "date $comparison ?$threadFilter", listOf(timestamp.toString()) + threadArgs, limit, ::readSms)
        val mms = query(Telephony.Mms.CONTENT_URI, "date $comparison ?$threadFilter", listOf((timestamp / 1000).toString()) + threadArgs, limit, ::readMms)
        val merged = (sms + mms).sortedByDescending { it.date }
        return limit?.let { merged.take(it) } ?: merged
    }

    fun newestTimestamp(): Long = findMessages(null, Long.MAX_VALUE, 1, older = true).firstOrNull()?.date ?: 0L

    private fun query(uri: Uri, selection: String, args: List<String>, limit: Int?, read: (Cursor) -> SmsMessage?): List<SmsMessage> =
        runCatching {
            resolver.query(uri, null, selection, args.toTypedArray(), "date DESC")?.use { cursor ->
                val result = mutableListOf<SmsMessage>()
                while ((limit == null || result.size < limit) && cursor.moveToNext()) {
                    runCatching { read(cursor) }.getOrNull()?.let(result::add)
                }
                result
            }
        }.onFailure { Log.w(TAG, "leitura de $uri falhou", it) }.getOrNull().orEmpty()

    private fun readSms(cursor: Cursor): SmsMessage = SmsMessage(
        id = cursor.long(Telephony.Sms._ID),
        threadId = cursor.long(Telephony.Sms.THREAD_ID),
        addresses = listOfNotNull(cursor.string(Telephony.Sms.ADDRESS)),
        body = cursor.string(Telephony.Sms.BODY).orEmpty(),
        date = cursor.long(Telephony.Sms.DATE),
        type = cursor.long(Telephony.Sms.TYPE).toInt(),
        read = cursor.long(Telephony.Sms.READ).toInt(),
        subscriptionId = cursor.long(Telephony.Sms.SUBSCRIPTION_ID).toInt(),
        event = SmsMessage.EVENT_TEXT,
        attachments = null,
    )

    private fun readMms(cursor: Cursor): SmsMessage {
        val id = cursor.long(Telephony.Mms._ID)
        val box = cursor.long(Telephony.Mms.MESSAGE_BOX).toInt()
        val parts = readParts(id)
        val addresses = readAddresses(id, box)
        val textEvent = if (parts.text != null) SmsMessage.EVENT_TEXT else 0
        val groupEvent = if (addresses.size >= 2) SmsMessage.EVENT_MULTI_TARGET else 0
        return SmsMessage(
            id = id,
            threadId = cursor.long(Telephony.Mms.THREAD_ID),
            addresses = addresses,
            body = parts.text.orEmpty(),
            date = cursor.long(Telephony.Mms.DATE) * 1000,
            type = boxToType(box),
            read = cursor.long(Telephony.Mms.READ).toInt(),
            subscriptionId = cursor.long(Telephony.Mms.SUBSCRIPTION_ID).toInt(),
            event = textEvent or groupEvent,
            attachments = parts.attachments,
        )
    }

    /** Os valores de caixa do MMS coincidem com os tipos do SMS (1 entrada, 2 enviada...). */
    private fun boxToType(box: Int): Int = box

    private class Parts(val text: String?, val attachments: List<SmsAttachment>)

    private fun readParts(messageId: Long): Parts {
        var text: String? = null
        val attachments = mutableListOf<SmsAttachment>()
        resolver.query(partUri, null, "mid = ?", arrayOf(messageId.toString()), null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val partId = cursor.long(Telephony.Mms.Part._ID)
                val mime = cursor.string(Telephony.Mms.Part.CONTENT_TYPE).orEmpty()
                if (mime.startsWith("text/plain")) {
                    text = cursor.string(Telephony.Mms.Part.TEXT) ?: readPartText(partId)
                    continue
                }
                if (mime == "application/smil") continue
                val name = cursor.string(Telephony.Mms.Part._DATA)?.substringAfterLast('/')
                    ?: cursor.string(Telephony.Mms.Part.NAME) ?: "part_$partId"
                attachments += SmsAttachment(partId, mime, thumbnailOf(partId, mime), name)
            }
        }
        return Parts(text, attachments)
    }

    private fun readPartText(partId: Long): String? = runCatching {
        resolver.openInputStream(ContentUris.withAppendedId(partUri, partId))?.use { it.reader().readText() }
    }.getOrNull()

    private fun thumbnailOf(partId: Long, mime: String): String? = runCatching {
        val uri = ContentUris.withAppendedId(partUri, partId)
        val bitmap: Bitmap = when {
            mime.startsWith("image/") -> ThumbnailUtils.extractThumbnail(ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)), THUMB, THUMB)
            mime.startsWith("video/") -> resolver.loadThumbnail(uri, Size(THUMB, THUMB), null)
            else -> return null
        }
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
        Base64.encodeToString(bytes, Base64.NO_WRAP)
    }.getOrNull()

    /** Na entrada, o remetente vem primeiro; na saída, só os destinatários. */
    private fun readAddresses(messageId: Long, box: Int): List<String> {
        val uri = "content://mms/$messageId/addr".toUri()
        val rows = resolver.query(uri, arrayOf("address", "type"), null, null, null)?.use { cursor ->
            generateSequence { cursor.takeIf { it.moveToNext() }?.let { it.getString(0) to it.getInt(1) } }.toList()
        }.orEmpty().filter { (address, _) -> !address.isNullOrBlank() && address != "insert-address-token" }
        val from = rows.filter { it.second == ADDR_FROM }.map { it.first }
        val others = rows.filter { it.second == ADDR_TO || it.second == ADDR_CC }.map { it.first }
        val ordered = if (box == Telephony.Mms.MESSAGE_BOX_INBOX) from + others else others
        return ordered.distinct()
    }

    /** Anexos de MMS são pequenos: lemos tudo para mandar o tamanho exato. */
    fun readPart(partId: Long): ByteArray? = runCatching {
        resolver.openInputStream(ContentUris.withAppendedId(partUri, partId))?.use { it.readBytes() }
    }.getOrNull()

    private fun Cursor.long(column: String): Long = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getLong) ?: 0L

    private fun Cursor.string(column: String): String? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getString)

    private companion object {
        const val TAG = "Elo/SmsStore"
        const val THUMB = 100
        const val ADDR_FROM = 137
        const val ADDR_TO = 151
        const val ADDR_CC = 130
    }
}
