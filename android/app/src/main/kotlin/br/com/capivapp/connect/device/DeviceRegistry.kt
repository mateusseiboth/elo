package br.com.capivapp.connect.device

import android.content.Context
import android.util.Log
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.PairedDeviceRecord
import br.com.capivapp.connect.core.TrustStore
import br.com.capivapp.connect.link.DeviceLink
import br.com.capivapp.connect.link.IncomingPayload
import br.com.capivapp.connect.link.LinkListener
import br.com.capivapp.connect.link.LinkSink
import br.com.capivapp.connect.plugin.PluginHost
import br.com.capivapp.connect.protocol.Identity
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import br.com.capivapp.connect.protocol.PairMessage
import br.com.capivapp.connect.protocol.PairOutcome
import br.com.capivapp.connect.protocol.PairState
import br.com.capivapp.connect.protocol.applyPairMessage
import br.com.capivapp.connect.protocol.buildPairRequest
import br.com.capivapp.connect.protocol.buildPairResponse
import br.com.capivapp.connect.protocol.verificationKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.InetAddress
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLSocket

/**
 * Todos os aparelhos que conhecemos. Recebe as conexões prontas do LAN, cuida do pareamento e
 * entrega os pacotes de aparelhos pareados ao [PluginHost].
 */
class DeviceRegistry(
    private val context: Context,
    private val trustStore: TrustStore,
    private val plugins: PluginHost,
) : LinkSink, LinkListener {
    private val devices = ConcurrentHashMap<String, Device>()
    private val pairTimers = ConcurrentHashMap<String, Job>()
    private val notifier = PairingNotifier(context)

    private val _snapshots = MutableStateFlow<List<DeviceSnapshot>>(emptyList())
    val snapshots: StateFlow<List<DeviceSnapshot>> = _snapshots.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Avisos curtos para a interface (pareamento recusado, tempo esgotado...). */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    init {
        trustStore.all().forEach { record ->
            devices[record.deviceId] = Device(record.deviceId, record.name, record.deviceType, record.protocolVersion).apply {
                pairState = PairState.Paired
                certificate = runCatching { record.x509 }.getOrNull()
            }
        }
        publish()
    }

    fun find(deviceId: String): Device? = devices[deviceId]

    fun connectedPaired(): List<Device> = devices.values.filter { it.isPaired && it.isReachable }

    override fun currentIdentity(): Identity = Elo.localDevice.buildIdentity(plugins.incomingCapabilities(), plugins.outgoingCapabilities())

    override fun isConnected(deviceId: String): Boolean = devices[deviceId]?.isReachable == true

    override fun onLinkReady(identity: Identity, certificate: X509Certificate, socket: SSLSocket, address: InetAddress, tcpPort: Int?) {
        val link = DeviceLink(socket, identity, certificate, Elo.links.tls, this)
        val device = devices.getOrPut(identity.deviceId) {
            Device(identity.deviceId, identity.deviceName, identity.deviceType, identity.protocolVersion)
        }
        val previous = synchronized(device) {
            device.identity = identity
            device.name = identity.deviceName
            device.type = identity.deviceType
            device.protocolVersion = identity.protocolVersion
            device.certificate = certificate
            device.link.also { device.link = link }
        }
        previous?.close()
        rememberAddress(device, address, tcpPort)
        link.start()
        publish()
        if (device.isPaired) plugins.onConnected(device)
    }

    private fun rememberAddress(device: Device, address: InetAddress, tcpPort: Int?) {
        if (!device.isPaired) return
        trustStore.update(device.id) {
            it.copy(
                name = device.name,
                type = device.type.wire,
                protocolVersion = device.protocolVersion,
                lastAddress = address.hostAddress,
                lastTcpPort = tcpPort ?: it.lastTcpPort,
            )
        }
    }

    override fun onClosed(link: DeviceLink) {
        val device = devices[link.deviceId] ?: return
        val stillCurrent = synchronized(device) {
            (device.link === link).also { if (it) device.link = null }
        }
        if (!stillCurrent) return
        cancelPairing(device, notifyPeer = false)
        if (device.isPaired) plugins.onDisconnected(device)
        if (!device.isPaired) devices.remove(device.id)
        publish()
    }

    override fun onPacket(link: DeviceLink, packet: Packet, payload: IncomingPayload?) {
        val device = devices[link.deviceId] ?: return
        if (packet.isType(PacketTypes.PAIR)) {
            onPairPacket(device, packet)
            return
        }
        if (!device.isPaired) {
            // O outro lado acha que ainda está pareado conosco: avisamos que não está.
            link.send(buildPairResponse(false))
            return
        }
        plugins.dispatch(device, packet, payload)
    }

    private fun onPairPacket(device: Device, packet: Packet) {
        val message = PairMessage.fromPacket(packet) ?: return
        val now = System.currentTimeMillis() / 1000
        val outcome = synchronized(device) {
            val (next, outcome) = applyPairMessage(device.pairState, message, now)
            device.pairState = next
            outcome
        }
        Log.i(TAG, "pareamento com ${device.name}: $outcome")
        when (outcome) {
            PairOutcome.NOTHING -> Unit
            PairOutcome.INCOMING_REQUEST -> onIncomingRequest(device)
            PairOutcome.UNPAIRED_AND_REQUESTED -> {
                forget(device)
                onIncomingRequest(device)
            }
            PairOutcome.PAIRED -> onPaired(device)
            PairOutcome.REJECTED -> onPairingEnded(device, R.string.pair_rejected)
            PairOutcome.UNPAIRED -> {
                forget(device)
                onPairingEnded(device, R.string.pair_unpaired_by_peer)
            }
            PairOutcome.CLOCK_SKEW -> onPairingEnded(device, R.string.pair_clock_skew)
        }
        publish()
    }

    private fun onIncomingRequest(device: Device) {
        startPairTimer(device)
        notifier.showRequest(device, verificationCodeOf(device))
    }

    fun requestPairing(deviceId: String) {
        val device = devices[deviceId] ?: return
        if (device.pairState is PairState.RequestedByPeer) {
            acceptPairing(deviceId)
            return
        }
        if (device.isPaired || !device.isReachable) return
        val timestamp = System.currentTimeMillis() / 1000
        device.pairState = PairState.Requested(timestamp)
        if (!device.send(buildPairRequest(timestamp))) {
            device.pairState = PairState.NotPaired
            emit(R.string.pair_unreachable, device)
            publish()
            return
        }
        startPairTimer(device)
        publish()
    }

    fun acceptPairing(deviceId: String) {
        val device = devices[deviceId] ?: return
        if (device.pairState !is PairState.RequestedByPeer) return
        if (!device.send(buildPairResponse(true))) {
            onPairingEnded(device, R.string.pair_unreachable)
            return
        }
        device.pairState = PairState.Paired
        onPaired(device)
    }

    fun rejectPairing(deviceId: String) {
        val device = devices[deviceId] ?: return
        cancelPairing(device, notifyPeer = true)
        publish()
    }

    fun unpair(deviceId: String) {
        val device = devices[deviceId] ?: return
        device.send(buildPairResponse(false))
        device.pairState = PairState.NotPaired
        forget(device)
        if (!device.isReachable) devices.remove(deviceId)
        publish()
    }

    private fun cancelPairing(device: Device, notifyPeer: Boolean) {
        val pending = device.pairState is PairState.Requested || device.pairState is PairState.RequestedByPeer
        if (!pending) return
        pairTimers.remove(device.id)?.cancel()
        notifier.cancel(device.id)
        device.pairState = PairState.NotPaired
        if (notifyPeer) device.send(buildPairResponse(false))
    }

    private fun onPaired(device: Device) {
        pairTimers.remove(device.id)?.cancel()
        notifier.cancel(device.id)
        val certificate = device.certificate ?: return
        trustStore.save(
            PairedDeviceRecord(
                deviceId = device.id,
                name = device.name,
                type = device.type.wire,
                protocolVersion = device.protocolVersion,
                certificate = TrustStore.encodeCertificate(certificate),
                lastAddress = device.link?.address?.hostAddress,
            ),
        )
        emit(R.string.pair_done, device)
        publish()
        if (device.isReachable) plugins.onConnected(device)
    }

    private fun onPairingEnded(device: Device, message: Int) {
        pairTimers.remove(device.id)?.cancel()
        notifier.cancel(device.id)
        device.pairState = PairState.NotPaired
        emit(message, device)
        publish()
    }

    private fun forget(device: Device) {
        trustStore.remove(device.id)
        plugins.onDisconnected(device)
    }

    private fun startPairTimer(device: Device) {
        pairTimers.remove(device.id)?.cancel()
        pairTimers[device.id] = Elo.scope.launch {
            delay(PAIR_TIMEOUT_MS)
            val pending = device.pairState is PairState.Requested || device.pairState is PairState.RequestedByPeer
            if (pending) onPairingEnded(device, R.string.pair_timeout)
        }
    }

    /** Código de 8 dígitos; os dois aparelhos mostram o mesmo. */
    fun verificationCodeOf(device: Device): String? {
        val timestamp = device.pairState.pendingTimestamp ?: return null
        val remote = device.certificate ?: return null
        return verificationKey(Elo.certificates.publicKeyBytes, remote.publicKey.encoded, timestamp)
    }

    /** Fecha as conexões para que os dois lados troquem a identidade de novo (capacidades mudaram). */
    fun reconnectAll() {
        devices.values.mapNotNull { it.link }.forEach { it.close() }
        Elo.links.broadcastIdentity()
    }

    private fun emit(message: Int, device: Device) {
        _messages.tryEmit(context.getString(message, device.name))
    }

    fun publish() {
        _snapshots.value = devices.values.map(::snapshotOf).sortedWith(compareByDescending<DeviceSnapshot> { it.isPaired }.thenBy { it.name })
    }

    private fun snapshotOf(device: Device): DeviceSnapshot = DeviceSnapshot(
        id = device.id,
        name = device.name,
        type = device.type,
        isPaired = device.isPaired,
        isReachable = device.isReachable,
        pairing = pairingUiOf(device),
        incoming = device.identity?.incomingCapabilities.orEmpty(),
        outgoing = device.identity?.outgoingCapabilities.orEmpty(),
    )

    private fun pairingUiOf(device: Device): PairingUi = when (device.pairState) {
        is PairState.Requested -> PairingUi.Requested(verificationCodeOf(device))
        is PairState.RequestedByPeer -> PairingUi.RequestedByPeer(verificationCodeOf(device))
        PairState.NotPaired, PairState.Paired -> PairingUi.None
    }

    private companion object {
        const val TAG = "Elo/Registry"
        const val PAIR_TIMEOUT_MS = 30_000L
    }
}
