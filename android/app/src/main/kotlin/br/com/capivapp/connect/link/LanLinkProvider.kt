package br.com.capivapp.connect.link

import android.content.Context
import android.os.SystemClock
import android.util.Log
import br.com.capivapp.connect.core.CertificateManager
import br.com.capivapp.connect.core.LocalDevice
import br.com.capivapp.connect.core.TrustStore
import br.com.capivapp.connect.protocol.Announcement
import br.com.capivapp.connect.protocol.Identity
import br.com.capivapp.connect.protocol.PROTOCOL_VERSION
import br.com.capivapp.connect.protocol.Packet
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** Quem recebe as conexões prontas (TLS feito e identidade conferida). */
interface LinkSink {
    fun currentIdentity(): Identity

    fun isConnected(deviceId: String): Boolean

    fun onLinkReady(identity: Identity, certificate: X509Certificate, socket: SSLSocket, address: InetAddress, tcpPort: Int?)
}

/**
 * Descoberta por UDP 1716, servidor TCP entre 1716 e 1764 e o handshake nos dois papéis.
 *
 * Quem recebe o UDP abre o TCP, manda a identidade em texto puro e vira servidor TLS. Quem
 * aceitou o TCP lê essa identidade e vira cliente TLS. Depois do TLS os dois trocam a
 * identidade completa, que precisa bater com a de antes.
 */
class LanLinkProvider(
    private val context: Context,
    private val localDevice: LocalDevice,
    certificates: CertificateManager,
    private val trustStore: TrustStore,
    private val sink: LinkSink,
) {
    val tls = Tls(certificates)
    private val mdns = MdnsDiscovery(context, localDevice.deviceId) { address ->
        thread(name = "elo-mdns", isDaemon = true) { sendUnicastIdentity(address) }
    }

    @Volatile private var tcpServer: ServerSocket? = null
    @Volatile private var udpServer: DatagramSocket? = null
    @Volatile private var running = false

    private val lastSeenByAddress = ConcurrentHashMap<InetAddress, Long>()

    val tcpPort: Int?
        get() = tcpServer?.localPort

    @Synchronized
    fun start() {
        if (running) return
        running = true
        openTcpServer()
        openUdpServer()
        mdns.start(tcpPort ?: MIN_PORT)
        broadcastIdentity()
    }

    @Synchronized
    fun stop() {
        running = false
        mdns.stop()
        tcpServer?.closeQuietly()
        udpServer?.closeQuietly()
        tcpServer = null
        udpServer = null
    }

    /** Rede mudou ou o usuário pediu para procurar de novo. */
    fun refresh() {
        if (!running) return
        openTcpServer()
        openUdpServer()
        mdns.restartDiscovery()
        broadcastIdentity()
    }

    private fun openTcpServer() {
        if (tcpServer != null) return
        val server = runCatching { SocketTuning.openServerSocket(MIN_PORT..MAX_PORT) }
            .onFailure { Log.e(TAG, "sem porta TCP livre", it) }
            .getOrNull() ?: return
        tcpServer = server
        thread(name = "elo-tcp", isDaemon = true) { acceptLoop(server) }
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running && !server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: continue
            thread(name = "elo-tcp-in", isDaemon = true) {
                runCatching { onTcpAccepted(socket) }.onFailure {
                    Log.w(TAG, "conexão recebida falhou", it)
                    socket.closeQuietly()
                }
            }
        }
    }

    private fun openUdpServer() {
        if (udpServer != null) return
        val server = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(UDP_PORT))
            }
        }.onFailure { Log.e(TAG, "porta UDP ocupada: só enviaremos anúncios", it) }.getOrNull() ?: return
        udpServer = server
        thread(name = "elo-udp", isDaemon = true) { receiveLoop(server) }
    }

    private fun receiveLoop(server: DatagramSocket) {
        while (running && !server.isClosed) {
            val datagram = DatagramPacket(ByteArray(MAX_IDENTITY_BYTES), MAX_IDENTITY_BYTES)
            if (runCatching { server.receive(datagram) }.isFailure) continue
            thread(name = "elo-udp-in", isDaemon = true) {
                runCatching { onUdpReceived(datagram) }.onFailure { Log.w(TAG, "anúncio UDP falhou", it) }
            }
        }
    }

    fun broadcastIdentity() {
        thread(name = "elo-broadcast", isDaemon = true) {
            val targets = listOf(InetAddress.getByName("255.255.255.255")) + knownAddresses()
            targets.forEach(::sendUnicastIdentity)
        }
    }

    /** Endereços onde os pareados estavam: ajuda quando o broadcast não passa pelo roteador. */
    private fun knownAddresses(): List<InetAddress> = trustStore.all().mapNotNull { record ->
        record.lastAddress?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
    }

    private fun sendUnicastIdentity(address: InetAddress) {
        val port = tcpPort ?: return
        val bytes = sink.currentIdentity().toDiscoveryPacket(port).toLine()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.send(DatagramPacket(bytes, bytes.size, address, UDP_PORT))
            }
        }.onFailure { Log.w(TAG, "anúncio para $address falhou: ${it.message}") }
    }

    /** Recebemos o anúncio de alguém: abrimos o TCP e viramos servidor TLS. */
    private fun onUdpReceived(datagram: DatagramPacket) {
        val address = datagram.address
        val text = String(datagram.data, 0, datagram.length, Charsets.UTF_8)
        val announcement = parseAnnouncement(text) ?: return
        if (announcement.deviceId == localDevice.deviceId) return
        if (sink.isConnected(announcement.deviceId)) return
        if (isRateLimited(address)) return
        val port = announcement.tcpPort ?: MIN_PORT
        if (port !in MIN_PORT..MAX_PORT) return
        connectTo(address, port, announcement)
    }

    /** Conecta direto num endereço conhecido, sem esperar anúncio. */
    fun connectTo(address: InetAddress, port: Int, announcement: Announcement) {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
            SocketTuning.enableKeepAlive(socket)
            val hello = sink.currentIdentity().toConnectionPacket(announcement.deviceId, announcement.protocolVersion)
            socket.getOutputStream().apply {
                write(hello.toLine())
                flush()
            }
            handshake(socket, announcement, TlsRole.SERVER, port)
        } catch (error: Exception) {
            Log.w(TAG, "conexão com ${announcement.deviceName} falhou: ${error.message}")
            socket.closeQuietly()
        }
    }

    /** Alguém viu nosso anúncio e conectou: lemos a identidade e viramos cliente TLS. */
    private fun onTcpAccepted(socket: Socket) {
        SocketTuning.enableKeepAlive(socket)
        if (isRateLimited(socket.inetAddress)) {
            socket.closeQuietly()
            return
        }
        socket.soTimeout = PLAIN_IDENTITY_TIMEOUT_MS
        val line = socket.getInputStream().readLineBounded(MAX_IDENTITY_BYTES)
        val announcement = parseAnnouncement(line)
        if (announcement == null || !isAddressedToUs(announcement) || announcement.deviceId == localDevice.deviceId) {
            socket.closeQuietly()
            return
        }
        handshake(socket, announcement, TlsRole.CLIENT, null)
    }

    private fun isAddressedToUs(announcement: Announcement): Boolean {
        val targetId = announcement.targetDeviceId
        val targetVersion = announcement.targetProtocolVersion
        if (targetId != null && targetId != localDevice.deviceId) return false
        return targetVersion == null || targetVersion == PROTOCOL_VERSION
    }

    private fun handshake(socket: Socket, announcement: Announcement, role: TlsRole, tcpPort: Int?) {
        if (announcement.protocolVersion < PROTOCOL_VERSION) {
            Log.i(TAG, "${announcement.deviceName} usa protocolo ${announcement.protocolVersion}; só falamos o 8")
            socket.closeQuietly()
            return
        }
        val pinned = trustStore.certificateOf(announcement.deviceId)
        val ssl = tls.wrap(socket, role, pinned)
        try {
            ssl.soTimeout = HANDSHAKE_TIMEOUT_MS
            ssl.startHandshake()
            val certificate = ssl.session.peerCertificates.first() as X509Certificate
            requireCommonName(certificate, announcement.deviceId)
            val identity = exchangeIdentity(ssl, announcement)
            ssl.soTimeout = 0
            sink.onLinkReady(identity, certificate, ssl, socket.inetAddress, tcpPort)
        } catch (error: Exception) {
            Log.w(TAG, "handshake com ${announcement.deviceName} falhou: ${error.message}")
            ssl.closeQuietly()
        }
    }

    private fun requireCommonName(certificate: X509Certificate, deviceId: String) {
        val commonName = CertificateManager.commonName(certificate)
        if (commonName != deviceId) throw IOException("certificado de outro aparelho: $commonName")
    }

    /** Depois do TLS cada lado manda a identidade completa; ela precisa bater com a de antes. */
    private fun exchangeIdentity(ssl: SSLSocket, announcement: Announcement): Identity {
        ssl.outputStream.apply {
            write(sink.currentIdentity().toPacket().toLine())
            flush()
        }
        ssl.soTimeout = SECURE_IDENTITY_TIMEOUT_MS
        val line = ssl.inputStream.readLineBounded(DeviceLink.MAX_PACKET_BYTES)
        val identity = Identity.fromPacket(Packet.parse(line))
        if (identity.deviceId != announcement.deviceId) throw IOException("deviceId mudou no meio do handshake")
        if (identity.protocolVersion != announcement.protocolVersion) throw IOException("protocolVersion mudou no meio do handshake")
        return identity
    }

    private fun parseAnnouncement(text: String): Announcement? =
        runCatching { Announcement.fromPacket(Packet.parse(text)) }.getOrNull()

    private fun isRateLimited(address: InetAddress): Boolean {
        val now = SystemClock.elapsedRealtime()
        val last = lastSeenByAddress.put(address, now)
        if (lastSeenByAddress.size > MAX_RATE_ENTRIES) lastSeenByAddress.clear()
        return last != null && now - last < RATE_LIMIT_MS
    }

    companion object {
        private const val TAG = "Elo/Lan"
        const val UDP_PORT = 1716
        const val MIN_PORT = 1716
        const val MAX_PORT = 1764
        private const val MAX_IDENTITY_BYTES = 8192
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val PLAIN_IDENTITY_TIMEOUT_MS = 5_000
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        private const val SECURE_IDENTITY_TIMEOUT_MS = 1_000
        private const val RATE_LIMIT_MS = 1_000L
        private const val MAX_RATE_ENTRIES = 255
    }
}
