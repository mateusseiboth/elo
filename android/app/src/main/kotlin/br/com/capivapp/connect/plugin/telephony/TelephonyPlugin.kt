package br.com.capivapp.connect.plugin.telephony

import br.com.capivapp.connect.core.runQuietly
import android.Manifest
import android.os.Bundle
import android.net.Uri
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.plugin.devicesAccepting
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.serialization.json.put

/** Chamada em curso, para repetir o evento com `isCancel` e detectar perdidas. */
private data class CallEvent(val event: String, val number: String?, val contactName: String?)

/**
 * Avisa o PC de chamadas (tocando, em conversa, perdida) com o nome do contato. O PC pode
 * silenciar o toque e, pela extensão do Elo, atender, recusar ou desligar.
 */
class TelephonyPlugin(private val context: Context) : Plugin() {
    override val key = "telephony"
    override val titleRes = R.string.plugin_telephony
    override val descriptionRes = R.string.plugin_telephony_description
    override val permissions = listOf(
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.READ_CALL_LOG,
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.ANSWER_PHONE_CALLS,
        Manifest.permission.CALL_PHONE,
    )
    override val outgoingTypes = setOf(PacketTypes.TELEPHONY)
    override val handlers = mapOf(
        PacketTypes.TELEPHONY_REQUEST_MUTE to PacketHandler { _, _, _ -> muteRinger() },
        PacketTypes.ELO_TELEPHONY_ACTION to PacketHandler { _, packet, _ -> onCallAction(packet) },
    )

    @Volatile private var last: CallEvent? = null
    @Volatile private var muted = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
            @Suppress("DEPRECATION")
            val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
            // Sem READ_CALL_LOG o Android manda o evento duas vezes, uma delas sem número.
            if (number == null && hasPermission(Manifest.permission.READ_CALL_LOG)) return
            onCallState(state, number)
        }
    }

    private val stateStrategies: Map<String, (String?) -> Unit> = mapOf(
        TelephonyManager.EXTRA_STATE_RINGING to { number -> onRinging(number) },
        TelephonyManager.EXTRA_STATE_OFFHOOK to { number -> onTalking(number) },
        TelephonyManager.EXTRA_STATE_IDLE to { _ -> onIdle() },
    )

    override fun onStart(context: Context) {
        context.registerReceiver(receiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED))
    }

    override fun onStop(context: Context) {
        runQuietly { context.unregisterReceiver(receiver) }
        unmuteRinger()
    }

    override fun onConnected(device: Device) {
        val current = last ?: return
        device.send(buildPacket(current, cancel = false))
    }

    private fun onCallState(state: String, number: String?) = stateStrategies[state]?.invoke(number)

    private fun onRinging(number: String?) {
        unmuteRinger()
        publish(CallEvent("ringing", number ?: last?.number, ContactLookup.findName(context, number)))
    }

    private fun onTalking(number: String?) {
        val previous = last
        val resolved = number ?: previous?.number
        publish(CallEvent("talking", resolved, previous?.contactName ?: ContactLookup.findName(context, resolved)))
    }

    private fun onIdle() {
        val previous = last ?: return
        last = null
        sendToPhonePeers(buildPacket(previous, cancel = true))
        if (previous.event == "ringing") sendToPhonePeers(buildPacket(previous.copy(event = "missedCall"), cancel = false))
        unmuteRinger()
    }

    private fun publish(event: CallEvent) {
        last = event
        sendToPhonePeers(buildPacket(event, cancel = false))
    }

    private fun sendToPhonePeers(packet: Packet) = devicesAccepting(PacketTypes.TELEPHONY).forEach { it.send(packet) }

    private fun buildPacket(event: CallEvent, cancel: Boolean): Packet {
        val contact = ContactLookup.find(context, event.number)
        return Packet.create(PacketTypes.TELEPHONY) {
            put("event", event.event)
            event.number?.let { put("phoneNumber", it) }
            (event.contactName ?: contact.name ?: event.number)?.let { put("contactName", it) }
            contact.photoBase64?.takeIf { !cancel }?.let { put("phoneThumbnail", it) }
            if (cancel) put("isCancel", true)
        }
    }

    private fun muteRinger() {
        if (muted) return
        val audio = context.getSystemService(AudioManager::class.java)
        runCatching { audio.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0) }
            .onSuccess { muted = true }
            .onFailure { Log.w(TAG, "não deu para silenciar", it) }
    }

    private fun unmuteRinger() {
        if (!muted) return
        val audio = context.getSystemService(AudioManager::class.java)
        runQuietly { audio.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0) }
        muted = false
    }

    /** Cada ação com a permissão que ela exige. */
    private class CallAction(val permission: String, val run: (TelecomManager, Packet) -> Unit)

    private val callActions: Map<String, CallAction> = mapOf(
        "answer" to CallAction(Manifest.permission.ANSWER_PHONE_CALLS) { telecom, _ -> answer(telecom) },
        "reject" to CallAction(Manifest.permission.ANSWER_PHONE_CALLS) { telecom, _ -> endCall(telecom) },
        "hangup" to CallAction(Manifest.permission.ANSWER_PHONE_CALLS) { telecom, _ -> endCall(telecom) },
        "call" to CallAction(Manifest.permission.CALL_PHONE) { telecom, packet -> placeCall(telecom, packet.string("number")) },
    )

    private fun onCallAction(packet: Packet) {
        val action = callActions[packet.string("action")] ?: return
        if (!hasPermission(action.permission)) return
        action.run(context.getSystemService(TelecomManager::class.java), packet)
    }

    /** "Ligar" no computador: o celular disca e a ligação segue nele. */
    @SuppressLint("MissingPermission")
    private fun placeCall(telecom: TelecomManager, number: String?) {
        val digits = number?.filter { it.isDigit() || it == '+' }?.takeIf { it.isNotEmpty() } ?: return
        runCatching { telecom.placeCall(Uri.fromParts("tel", digits, null), Bundle()) }.onFailure { Log.w(TAG, "ligar falhou", it) }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun answer(telecom: TelecomManager) {
        runCatching { telecom.acceptRingingCall() }.onFailure { Log.w(TAG, "atender falhou", it) }
    }

    @SuppressLint("MissingPermission")
    private fun endCall(telecom: TelecomManager) {
        @Suppress("DEPRECATION")
        runCatching { telecom.endCall() }.onFailure { Log.w(TAG, "desligar falhou", it) }
    }

    private fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "Elo/Telephony"
    }
}
