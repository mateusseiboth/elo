package br.com.capivapp.connect.device

import br.com.capivapp.connect.link.DeviceLink
import br.com.capivapp.connect.link.OutgoingPayload
import br.com.capivapp.connect.link.PayloadListener
import br.com.capivapp.connect.protocol.DeviceType
import br.com.capivapp.connect.protocol.Identity
import br.com.capivapp.connect.protocol.PacketTypes
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PairState
import java.security.cert.X509Certificate

/** Um aparelho conhecido: pareado, próximo ou os dois. */
class Device(
    val id: String,
    @Volatile var name: String,
    @Volatile var type: DeviceType,
    @Volatile var protocolVersion: Int,
) {
    @Volatile var identity: Identity? = null
    @Volatile var certificate: X509Certificate? = null
    @Volatile var link: DeviceLink? = null
    @Volatile var pairState: PairState = PairState.NotPaired

    val isPaired: Boolean
        get() = pairState == PairState.Paired

    val isReachable: Boolean
        get() = link?.isOpen == true

    /** O outro lado declarou que aceita esse tipo de pacote. */
    fun canReceive(type: String): Boolean = identity?.canReceive(type) ?: false

    /** Só pareados recebem pacotes, e só os tipos que anunciaram. Pareamento passa sempre. */
    fun send(packet: Packet): Boolean {
        val current = link ?: return false
        if (!isAllowed(packet.type)) return false
        return current.send(packet)
    }

    fun sendWithPayload(packet: Packet, payload: OutgoingPayload, listener: PayloadListener = object : PayloadListener {}): Boolean {
        val current = link ?: return false
        if (!isAllowed(packet.type)) return false
        return current.sendWithPayload(packet, payload, listener)
    }

    private fun isAllowed(type: String): Boolean {
        if (type == PacketTypes.PAIR) return true
        return isPaired && canReceive(type)
    }
}

/** Retrato imutável para a interface. */
data class DeviceSnapshot(
    val id: String,
    val name: String,
    val type: DeviceType,
    val isPaired: Boolean,
    val isReachable: Boolean,
    val pairing: PairingUi,
    val incoming: List<String>,
    val outgoing: List<String>,
) {
    fun canReceive(type: String): Boolean = type in incoming

    fun canSend(type: String): Boolean = type in outgoing
}

/** Estado do pareamento como a interface precisa. */
sealed interface PairingUi {
    data object None : PairingUi

    data class Requested(val code: String?) : PairingUi

    data class RequestedByPeer(val code: String?) : PairingUi
}
