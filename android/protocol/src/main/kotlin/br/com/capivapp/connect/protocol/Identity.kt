package br.com.capivapp.connect.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

const val PROTOCOL_VERSION: Int = 8

private const val MAX_DEVICE_NAME = 32
private const val FORBIDDEN_NAME_CHARS = "\"',;:.!?()[]<>"
private const val DEFAULT_DEVICE_NAME = "Dispositivo"

enum class DeviceType(val wire: String) {
    DESKTOP("desktop"),
    LAPTOP("laptop"),
    PHONE("phone"),
    TABLET("tablet"),
    TV("tv");

    companion object {
        /** Tipo desconhecido vira `DESKTOP`: o tipo só escolhe o ícone. */
        fun parse(text: String?): DeviceType = entries.firstOrNull { it.wire == text } ?: DESKTOP
    }
}

/** Identidade completa, trocada depois do TLS. */
data class Identity(
    val deviceId: String,
    val deviceName: String,
    val deviceType: DeviceType,
    val protocolVersion: Int,
    val incomingCapabilities: List<String>,
    val outgoingCapabilities: List<String>,
) {
    fun toPacket(): Packet = Packet.create(PacketTypes.IDENTITY) {
        put("deviceId", JsonPrimitive(deviceId))
        put("deviceName", JsonPrimitive(deviceName))
        put("deviceType", JsonPrimitive(deviceType.wire))
        put("protocolVersion", JsonPrimitive(protocolVersion))
        put("incomingCapabilities", JsonArray(incomingCapabilities.map(::JsonPrimitive)))
        put("outgoingCapabilities", JsonArray(outgoingCapabilities.map(::JsonPrimitive)))
    }

    /** Pacote do broadcast UDP. */
    fun toDiscoveryPacket(tcpPort: Int): Packet = toShortPacket().withBody { put("tcpPort", JsonPrimitive(tcpPort)) }

    /** Pacote em texto puro que quem abre o TCP manda antes do TLS. */
    fun toConnectionPacket(targetDeviceId: String, targetProtocolVersion: Int): Packet = toShortPacket().withBody {
        put("targetDeviceId", JsonPrimitive(targetDeviceId))
        put("targetProtocolVersion", JsonPrimitive(targetProtocolVersion))
    }

    fun canReceive(type: String): Boolean = type in incomingCapabilities

    fun canSend(type: String): Boolean = type in outgoingCapabilities

    private fun toShortPacket(): Packet = Packet.create(PacketTypes.IDENTITY) {
        put("deviceId", JsonPrimitive(deviceId))
        put("deviceName", JsonPrimitive(deviceName))
        put("deviceType", JsonPrimitive(deviceType.wire))
        put("protocolVersion", JsonPrimitive(protocolVersion))
    }

    companion object {
        fun fromPacket(packet: Packet): Identity {
            val announcement = Announcement.fromPacket(packet)
            return Identity(
                deviceId = announcement.deviceId,
                deviceName = announcement.deviceName,
                deviceType = DeviceType.parse(packet.string("deviceType")),
                protocolVersion = announcement.protocolVersion,
                incomingCapabilities = packet.strings("incomingCapabilities"),
                outgoingCapabilities = packet.strings("outgoingCapabilities"),
            )
        }
    }
}

/** O que se sabe de um aparelho antes do TLS (broadcast UDP ou identidade em texto puro). */
data class Announcement(
    val deviceId: String,
    val deviceName: String,
    val deviceType: DeviceType,
    val protocolVersion: Int,
    val tcpPort: Int?,
    val targetDeviceId: String?,
    val targetProtocolVersion: Int?,
) {
    companion object {
        fun fromPacket(packet: Packet): Announcement {
            if (!packet.isType(PacketTypes.IDENTITY)) throw ProtocolException("identidade inválida: tipo ${packet.type}")
            val deviceId = packet.string("deviceId").orEmpty()
            if (!isValidDeviceId(deviceId)) throw ProtocolException("identidade inválida: deviceId \"$deviceId\"")
            val protocolVersion = packet.int("protocolVersion")?.takeIf { it >= 0 }
                ?: throw ProtocolException("identidade inválida: sem protocolVersion")
            return Announcement(
                deviceId = deviceId,
                deviceName = sanitizeDeviceName(packet.string("deviceName").orEmpty()),
                deviceType = DeviceType.parse(packet.string("deviceType")),
                protocolVersion = protocolVersion,
                tcpPort = packet.int("tcpPort")?.takeIf { it in 1..65535 },
                targetDeviceId = packet.string("targetDeviceId"),
                targetProtocolVersion = packet.int("targetProtocolVersion"),
            )
        }
    }
}

private val deviceIdPattern = Regex("^[a-zA-Z0-9_-]{32,38}$")

/** 32 a 38 caracteres `[a-zA-Z0-9_-]`. */
fun isValidDeviceId(deviceId: String): Boolean = deviceIdPattern.matches(deviceId)

/** UUIDv4 sem hífens, como manda a especificação. */
fun generateDeviceId(): String = UUID.randomUUID().toString().replace("-", "")

fun sanitizeDeviceName(name: String): String {
    val cleaned = name.filterNot { it in FORBIDDEN_NAME_CHARS }
    val trimmed = cleaned.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").take(MAX_DEVICE_NAME).trimEnd()
    return trimmed.ifEmpty { DEFAULT_DEVICE_NAME }
}
