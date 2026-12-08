package br.com.capivapp.connect.core

import android.content.Context
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x500.style.IETFUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * Chave EC P-256 e certificado autoassinado deste aparelho.
 *
 * A chave fica em PKCS#8 num arquivo privado do app: o AndroidKeyStore não entrega a chave
 * ao `KeyManager` do TLS que montamos à mão, então seguimos o mesmo caminho do KDE Connect.
 */
class CertificateManager(context: Context, private val deviceId: String) {
    private val keyFile = File(context.filesDir, "elo_private_key.der")
    private val certificateFile = File(context.filesDir, "elo_certificate.der")

    val privateKey: PrivateKey
    val certificate: X509Certificate

    init {
        val (key, cert) = readStored() ?: generate()
        privateKey = key
        certificate = cert
    }

    val publicKeyBytes: ByteArray
        get() = certificate.publicKey.encoded

    private fun readStored(): Pair<PrivateKey, X509Certificate>? = runCatching {
        if (!keyFile.exists() || !certificateFile.exists()) return null
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
        val cert = parseCertificate(certificateFile.readBytes())
        cert.takeIf { isUsable(it) }?.let { key to it }
    }.getOrNull()

    private fun isUsable(cert: X509Certificate): Boolean {
        val now = Date()
        return commonName(cert) == deviceId && cert.notAfter.after(now) && cert.notBefore.before(now)
    }

    private fun generate(): Pair<PrivateKey, X509Certificate> {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val bytes = buildCertificate(pair.private, pair.public)
        keyFile.writeBytes(pair.private.encoded)
        certificateFile.writeBytes(bytes)
        return pair.private to parseCertificate(bytes)
    }

    private fun buildCertificate(key: PrivateKey, publicKey: PublicKey): ByteArray {
        // O BouncyCastle grava datas conforme o Locale padrão; em alguns idiomas isso gera um
        // certificado ilegível. Fixamos inglês só durante a geração.
        val originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
        try {
            val name = X500NameBuilder(BCStyle.INSTANCE)
                .addRDN(BCStyle.CN, deviceId)
                .addRDN(BCStyle.OU, "KDE Connect")
                .addRDN(BCStyle.O, "KDE")
                .build()
            val today = LocalDate.now()
            val notBefore = Date.from(today.minusYears(1).atStartOfDay(ZoneId.systemDefault()).toInstant())
            val notAfter = Date.from(today.plusYears(10).atStartOfDay(ZoneId.systemDefault()).toInstant())
            val serial = BigInteger(64, SecureRandom()).add(BigInteger.ONE)
            val signer = JcaContentSignerBuilder("SHA256withECDSA").build(key)
            return JcaX509v3CertificateBuilder(name, serial, notBefore, notAfter, name, publicKey).build(signer).encoded
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    companion object {
        private val factory: CertificateFactory = CertificateFactory.getInstance("X.509")

        fun parseCertificate(bytes: ByteArray): X509Certificate =
            factory.generateCertificate(bytes.inputStream()) as X509Certificate

        fun commonName(cert: X509Certificate): String? = runCatching {
            val rdn = X500Name(cert.subjectX500Principal.name).getRDNs(BCStyle.CN).firstOrNull() ?: return null
            IETFUtils.valueToString(rdn.first.value)
        }.getOrNull()
    }
}
