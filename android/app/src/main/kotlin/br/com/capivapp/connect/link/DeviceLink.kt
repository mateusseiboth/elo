package br.com.capivapp.connect.link

import android.util.Log
import br.com.capivapp.connect.protocol.Identity
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.ProtocolException
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** Quem recebe o que chega por um [DeviceLink]. */
interface LinkListener {
    fun onPacket(link: DeviceLink, packet: Packet, payload: IncomingPayload?)

    fun onClosed(link: DeviceLink)
}

/** Uma conexão TLS ativa com outro aparelho, depois da troca de identidade. */
class DeviceLink(
    private val socket: SSLSocket,
    val identity: Identity,
    val peerCertificate: X509Certificate,
    private val tls: Tls,
    private val listener: LinkListener,
) {
    val deviceId: String = identity.deviceId
    val address: InetAddress = socket.inetAddress
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "elo-write-${identity.deviceId}").apply { isDaemon = true } }
    private val closed = AtomicBoolean(false)

    val isOpen: Boolean
        get() = !closed.get()

    fun start() {
        thread(name = "elo-link-$deviceId", isDaemon = true) { readLoop() }
    }

    private fun readLoop() {
        try {
            val input = BufferedInputStream(socket.inputStream)
            while (!closed.get()) {
                val line = readNextLine(input) ?: continue
                if (line.isBlank()) continue
                dispatch(line)
            }
        } catch (error: IOException) {
            Log.i(TAG, "conexão com $deviceId encerrada: ${error.message}")
        } finally {
            close()
        }
    }

    private fun readNextLine(input: BufferedInputStream): String? = try {
        input.readLineBounded(MAX_PACKET_BYTES)
    } catch (_: LineTooLongException) {
        null
    } catch (_: SocketTimeoutException) {
        null
    }

    private fun dispatch(line: String) {
        val packet = try {
            Packet.parse(line)
        } catch (error: ProtocolException) {
            Log.w(TAG, "pacote descartado: ${error.message}")
            return
        }
        val payload = packet.payloadPort?.let { port ->
            IncomingPayload(packet.payloadSize ?: -1, address, port, tls, peerCertificate)
        }
        runCatching { listener.onPacket(this, packet, payload) }
            .onFailure { Log.e(TAG, "erro tratando ${packet.type}", it) }
    }

    /** Escrita fica numa fila própria: quem chama pode estar na thread principal. */
    fun send(packet: Packet): Boolean {
        if (closed.get()) return false
        return enqueue { writeNow(packet) }
    }

    private fun writeNow(packet: Packet): Boolean = try {
        socket.outputStream.write(packet.toLine())
        socket.outputStream.flush()
        true
    } catch (error: IOException) {
        Log.w(TAG, "falha ao enviar ${packet.type}", error)
        close()
        false
    }

    private fun enqueue(task: () -> Unit): Boolean =
        runCatching { writer.execute(task) }.isSuccess

    /**
     * Envia o pacote anunciando o payload e serve o conteúdo numa porta entre 1739 e 1764.
     * Quem envia é o servidor TLS; o outro lado conecta como cliente.
     */
    fun sendWithPayload(packet: Packet, payload: OutgoingPayload, listener: PayloadListener): Boolean {
        if (closed.get()) return false
        return enqueue { announcePayload(packet, payload, listener) }
    }

    private fun announcePayload(packet: Packet, payload: OutgoingPayload, listener: PayloadListener) {
        val server = try {
            SocketTuning.openServerSocket(PAYLOAD_PORTS)
        } catch (error: IOException) {
            listener.onFailed(error)
            return
        }
        if (!writeNow(packet.withPayload(payload.size, server.localPort))) {
            server.closeQuietly()
            listener.onFailed(IOException("conexão encerrada"))
            return
        }
        thread(name = "elo-payload-$deviceId", isDaemon = true) { servePayload(server, payload, listener) }
    }

    private fun servePayload(server: ServerSocket, payload: OutgoingPayload, listener: PayloadListener) {
        try {
            server.soTimeout = ACCEPT_TIMEOUT_MS
            val raw = server.accept()
            SocketTuning.enableKeepAlive(raw)
            val ssl = tls.wrap(raw, TlsRole.SERVER, peerCertificate)
            ssl.use { copyPayload(it, payload, listener) }
            listener.onFinished()
        } catch (error: Exception) {
            Log.w(TAG, "payload não entregue a $deviceId", error)
            listener.onFailed(error)
        } finally {
            server.closeQuietly()
        }
    }

    private fun copyPayload(ssl: SSLSocket, payload: OutgoingPayload, listener: PayloadListener) {
        ssl.startHandshake()
        val output = ssl.outputStream
        payload.open().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            var sent = 0L
            var lastReport = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                sent += read
                lastReport = reportProgress(listener, sent, payload.size, lastReport)
            }
            output.flush()
        }
    }

    private fun reportProgress(listener: PayloadListener, sent: Long, total: Long, lastReport: Long): Long {
        val now = System.currentTimeMillis()
        if (now - lastReport < PROGRESS_INTERVAL_MS) return lastReport
        listener.onProgress(sent, total)
        return now
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        writer.shutdown()
        // Fechar o TLS escreve na rede; quem chama pode estar na thread principal.
        thread(name = "elo-close", isDaemon = true) { socket.closeQuietly() }
        listener.onClosed(this)
    }

    companion object {
        private const val TAG = "Elo/Link"
        const val MAX_PACKET_BYTES = 32 * 1024 * 1024
        val PAYLOAD_PORTS = 1739..1764
        private const val ACCEPT_TIMEOUT_MS = 10_000
        private const val BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 500L
    }
}
