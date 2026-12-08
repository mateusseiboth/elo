package br.com.capivapp.connect.link

import android.annotation.SuppressLint
import br.com.capivapp.connect.core.CertificateManager
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Papel no TLS. Quem abriu o TCP é o servidor; quem aceitou é o cliente. */
enum class TlsRole { SERVER, CLIENT }

/**
 * Montagem do TLS do protocolo. Certificados são autoassinados: antes do pareamento aceitamos
 * qualquer um (TOFU) e depois só o certificado guardado.
 */
class Tls(private val certificates: CertificateManager) {
    private val keyManagers: Array<KeyManager> by lazy {
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("elo", certificates.privateKey, CharArray(0), arrayOf(certificates.certificate))
        }
        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, CharArray(0)) }.keyManagers
    }

    /** `pinned` nulo = aparelho não pareado, aceita qualquer certificado. */
    fun wrap(socket: Socket, role: TlsRole, pinned: X509Certificate?): SSLSocket {
        // TLS 1.2, como o kdeconnect-android: o 1.3 dá problema em alguns aparelhos.
        val context = SSLContext.getInstance("TLSv1.2").apply {
            init(keyManagers, arrayOf(PinningTrustManager(pinned)), SecureRandom())
        }
        val host = socket.inetAddress.hostAddress
        val ssl = context.socketFactory.createSocket(socket, host, socket.port, true) as SSLSocket
        ssl.useClientMode = role == TlsRole.CLIENT
        configureClientAuth(ssl, role, pinned)
        return ssl
    }

    private fun configureClientAuth(ssl: SSLSocket, role: TlsRole, pinned: X509Certificate?) {
        if (role == TlsRole.CLIENT) return
        if (pinned != null) {
            ssl.needClientAuth = true
            return
        }
        ssl.wantClientAuth = true
    }
}

/** Confere o certificado do outro lado contra o guardado, byte a byte. */
@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
private class PinningTrustManager(private val pinned: X509Certificate?) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun check(chain: Array<out X509Certificate>?) {
        val presented = chain?.firstOrNull() ?: throw CertificateException("sem certificado")
        val expected = pinned ?: return
        if (!presented.encoded.contentEquals(expected.encoded)) throw CertificateException("certificado diferente do pareado")
    }
}
