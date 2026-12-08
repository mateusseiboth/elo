package br.com.capivapp.connect.link

import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate

/** Payload que vamos enviar. `size` -1 = fluxo sem tamanho definido. */
class OutgoingPayload(val size: Long, val open: () -> InputStream)

/** Andamento do envio de payload. */
interface PayloadListener {
    fun onProgress(sent: Long, total: Long) {}

    fun onFinished() {}

    fun onFailed(error: Throwable) {}
}

/**
 * Payload anunciado por um pacote recebido. Só conecta quando alguém chama [open]; se ninguém
 * abrir, quem enviou desiste sozinho depois de alguns segundos.
 */
class IncomingPayload(
    val size: Long,
    private val address: InetAddress,
    private val port: Int,
    private val tls: Tls,
    private val pinned: X509Certificate,
) {
    /** Quem recebe é cliente TLS, já com o certificado pareado. */
    fun open(): InputStream {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
            SocketTuning.enableKeepAlive(socket)
            val ssl = tls.wrap(socket, TlsRole.CLIENT, pinned)
            ssl.soTimeout = READ_TIMEOUT_MS
            ssl.startHandshake()
            return SocketInputStream(ssl.inputStream, ssl)
        } catch (error: Exception) {
            socket.closeQuietly()
            throw error
        }
    }

    fun readBytes(): ByteArray = open().use { it.readBytes() }

    private class SocketInputStream(input: InputStream, private val socket: Socket) : FilterInputStream(input) {
        override fun close() {
            socket.closeQuietly()
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 30_000
    }
}
