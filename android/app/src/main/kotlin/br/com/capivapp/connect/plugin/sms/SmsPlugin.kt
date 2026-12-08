package br.com.capivapp.connect.plugin.sms

import br.com.capivapp.connect.core.runQuietly
import android.Manifest
import android.content.Context
import android.database.ContentObserver
import androidx.core.net.toUri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.telephony.SmsManager
import android.util.Log
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.OutgoingPayload
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.plugin.devicesAccepting
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import br.com.capivapp.connect.protocol.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.put
import java.util.concurrent.Executors

/**
 * SMS no PC (versão 2 do protocolo): lista de conversas, conversa, envio e anexos de MMS.
 * Mensagens novas vão sozinhas para o PC depois que ele pediu a lista pela primeira vez.
 */
class SmsPlugin(private val context: Context) : Plugin() {
    override val key = "sms"
    override val titleRes = R.string.plugin_sms
    override val descriptionRes = R.string.plugin_sms_description
    override val permissions = listOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS)
    override val outgoingTypes = setOf(PacketTypes.SMS_MESSAGES, PacketTypes.SMS_ATTACHMENT_FILE)
    override val handlers = mapOf(
        PacketTypes.SMS_REQUEST_CONVERSATIONS to PacketHandler { device, _, _ -> background { sendConversations(device) } },
        PacketTypes.SMS_REQUEST_CONVERSATION to PacketHandler { device, packet, _ -> background { sendConversation(device, packet) } },
        PacketTypes.SMS_REQUEST to PacketHandler { _, packet, _ -> background { sendSms(packet) } },
        PacketTypes.SMS_REQUEST_ATTACHMENT to PacketHandler { device, packet, _ -> background { sendAttachment(device, packet) } },
    )

    private val store = SmsStore(context)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "elo-sms").apply { isDaemon = true } }
    private val observerThread = HandlerThread("elo-sms-observer").apply { start() }
    private val observerHandler = Handler(observerThread.looper)

    @Volatile private var newestSent = 0L
    @Volatile private var hasBeenRequested = false

    private val observer = object : ContentObserver(observerHandler) {
        override fun onChange(selfChange: Boolean) {
            observerHandler.removeCallbacks(pushNew)
            observerHandler.postDelayed(pushNew, DEBOUNCE_MS)
        }
    }
    private val pushNew = Runnable { background { sendNewMessages() } }

    override fun onStart(context: Context) {
        background { newestSent = store.newestTimestamp() }
        runQuietly { context.contentResolver.registerContentObserver("content://mms-sms/".toUri(), true, observer) }
    }

    override fun onStop(context: Context) {
        context.contentResolver.unregisterContentObserver(observer)
    }

    private fun background(task: () -> Unit) {
        worker.execute { runCatching(task).onFailure { Log.e(TAG, "erro no SMS", it) } }
    }

    private fun sendConversations(device: Device) {
        hasBeenRequested = true
        store.findConversations().forEach { message -> device.send(buildMessages(listOf(message))) }
    }

    private fun sendConversation(device: Device, packet: Packet) {
        hasBeenRequested = true
        val threadId = packet.long("threadID") ?: return
        val start = packet.long("rangeStartTimestamp")?.takeIf { it >= 0 } ?: Long.MAX_VALUE
        val limit = packet.long("numberToRequest")?.takeIf { it > 0 }?.toInt()
        device.send(buildMessages(store.findMessages(threadId, start, limit, older = true)))
    }

    /** Envia ao PC o que chegou ou saiu desde a última vez. */
    private fun sendNewMessages() {
        if (!hasBeenRequested) return
        val fresh = store.findMessages(null, newestSent, null, older = false).filter { it.date > newestSent }
        if (fresh.isEmpty()) return
        newestSent = fresh.maxOf { it.date }
        val packet = buildMessages(fresh)
        devicesAccepting(PacketTypes.SMS_MESSAGES).forEach { it.send(packet) }
    }

    private fun buildMessages(messages: List<SmsMessage>): Packet = Packet.create(PacketTypes.SMS_MESSAGES) {
        put("messages", JsonArray(messages.map(SmsMessage::toJson)))
        put("version", PACKET_VERSION)
    }

    /**
     * Texto vai por SMS (dividido em partes se for longo). Com vários destinatários, um SMS para
     * cada: o envio de MMS em grupo e de anexos ainda não existe.
     */
    private fun sendSms(packet: Packet) {
        val body = packet.string("messageBody").orEmpty()
        if (body.isEmpty()) return
        val addresses = packet.objects("addresses").mapNotNull { it.string("address") }
            .ifEmpty { listOfNotNull(packet.string("phoneNumber")) }
        val manager = smsManagerFor(packet.int("subID") ?: -1)
        val parts = manager.divideMessage(body)
        addresses.forEach { address ->
            runCatching { manager.sendMultipartTextMessage(address, null, parts, null, null) }
                .onFailure { Log.w(TAG, "SMS para $address falhou", it) }
        }
    }

    /** Chip escolhido pelo PC; sem escolha, o padrão do sistema. */
    @Suppress("DEPRECATION")
    private fun smsManagerFor(subscriptionId: Int): SmsManager {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val base = context.getSystemService(SmsManager::class.java)
            return if (subscriptionId < 0) base else base.createForSubscriptionId(subscriptionId)
        }
        return if (subscriptionId < 0) SmsManager.getDefault() else SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
    }

    private fun sendAttachment(device: Device, packet: Packet) {
        val partId = packet.long("part_id") ?: return
        val name = packet.string("unique_identifier") ?: return
        val bytes = store.readPart(partId) ?: return
        val reply = Packet.create(PacketTypes.SMS_ATTACHMENT_FILE) { put("filename", name) }
        device.sendWithPayload(reply, OutgoingPayload(bytes.size.toLong()) { bytes.inputStream() })
    }

    private companion object {
        const val TAG = "Elo/Sms"
        const val PACKET_VERSION = 2
        const val DEBOUNCE_MS = 500L
    }
}
