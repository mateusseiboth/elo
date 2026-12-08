package app.elo.android.plugin.telephony

import app.elo.android.core.runQuietly
import android.Manifest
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
import app.elo.android.R
import app.elo.android.device.Device
import app.elo.android.plugin.PacketHandler
import app.elo.android.plugin.Plugin
import app.elo.android.plugin.devicesAccepting
import app.elo.protocol.Packet
import app.elo.protocol.PacketTypes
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
    )
    override val outgoingTypes = setOf(PacketTypes.TELEPHONY)
    override val handlers = mapOf(
        PacketTypes.TELEPHONY_REQUEST_MUTE to PacketHandler { _, _, _ -> muteRinger() },
        PacketTypes.ELO_TELEPHONY_ACTION to PacketHandler { _, packet, _ -> onCallAction(packet.string("action")) },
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

    private val callActions: Map<String, (TelecomManager) -> Unit> = mapOf(
        "answer" to { telecom -> answer(telecom) },
        "reject" to { telecom -> endCall(telecom) },
        "hangup" to { telecom -> endCall(telecom) },
    )

    private fun onCallAction(action: String?) {
        if (!hasPermission(Manifest.permission.ANSWER_PHONE_CALLS)) return
        val telecom = context.getSystemService(TelecomManager::class.java)
        callActions[action]?.invoke(telecom)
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
