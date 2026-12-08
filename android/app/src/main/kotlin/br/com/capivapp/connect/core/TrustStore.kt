package br.com.capivapp.connect.core

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import br.com.capivapp.connect.protocol.DeviceType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.cert.X509Certificate

/** Aparelho pareado, como fica gravado. */
@Serializable
data class PairedDeviceRecord(
    val deviceId: String,
    val name: String,
    val type: String,
    val protocolVersion: Int,
    val certificate: String,
    val lastAddress: String? = null,
    val lastTcpPort: Int? = null,
) {
    val deviceType: DeviceType
        get() = DeviceType.parse(type)

    val x509: X509Certificate
        get() = CertificateManager.parseCertificate(Base64.decode(certificate, Base64.NO_WRAP))
}

/** Aparelhos pareados e o certificado de cada um (pinagem). */
class TrustStore(context: Context) {
    private val prefs = context.getSharedPreferences("elo_trusted_devices", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun all(): List<PairedDeviceRecord> = prefs.all.values.mapNotNull { value ->
        runCatching { json.decodeFromString<PairedDeviceRecord>(value as String) }.getOrNull()
    }

    fun find(deviceId: String): PairedDeviceRecord? =
        prefs.getString(deviceId, null)?.let { runCatching { json.decodeFromString<PairedDeviceRecord>(it) }.getOrNull() }

    fun isTrusted(deviceId: String): Boolean = prefs.contains(deviceId)

    fun certificateOf(deviceId: String): X509Certificate? = find(deviceId)?.let { runCatching { it.x509 }.getOrNull() }

    fun save(record: PairedDeviceRecord) = prefs.edit { putString(record.deviceId, json.encodeToString(record)) }

    fun update(deviceId: String, change: (PairedDeviceRecord) -> PairedDeviceRecord) {
        val current = find(deviceId) ?: return
        save(change(current))
    }

    fun remove(deviceId: String) = prefs.edit { remove(deviceId) }

    companion object {
        fun encodeCertificate(certificate: X509Certificate): String =
            Base64.encodeToString(certificate.encoded, Base64.NO_WRAP)
    }
}
