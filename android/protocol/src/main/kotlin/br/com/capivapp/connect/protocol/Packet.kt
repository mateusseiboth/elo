package br.com.capivapp.connect.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Um pacote do protocolo: uma linha de JSON compacto terminada em `\n`. */
data class Packet(
    val id: Long,
    val type: String,
    val body: JsonObject,
    val payloadSize: Long? = null,
    val payloadTransferInfo: JsonObject? = null,
) {
    fun toLine(): ByteArray = (toJson().toString() + "\n").toByteArray(Charsets.UTF_8)

    fun toJson(): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("type", JsonPrimitive(type))
        put("body", body)
        payloadSize?.let { put("payloadSize", JsonPrimitive(it)) }
        payloadTransferInfo?.let { put("payloadTransferInfo", it) }
    }

    fun withPayload(size: Long, port: Int): Packet =
        copy(payloadSize = size, payloadTransferInfo = buildJsonObject { put("port", JsonPrimitive(port)) })

    fun withBody(extra: JsonObjectBuilder.() -> Unit): Packet =
        copy(body = JsonObject(body + buildJsonObject(extra)))

    val payloadPort: Int?
        get() = payloadTransferInfo?.get("port")?.asLong()?.toInt()?.takeIf { it in 1..65535 }

    val hasPayload: Boolean
        get() = payloadPort != null

    fun isType(kind: String): Boolean = type == kind

    fun has(key: String): Boolean = body.containsKey(key)

    fun string(key: String): String? = (body[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    fun bool(key: String): Boolean? = (body[key] as? JsonPrimitive)?.booleanOrNull

    /** Aceita inteiro ou número com ponto (o protocolo só tem `Number`). */
    fun long(key: String): Long? = body[key]?.asLong()

    fun int(key: String): Int? = long(key)?.toInt()

    fun double(key: String): Double? = (body[key] as? JsonPrimitive)?.doubleOrNull

    fun strings(key: String): List<String> =
        (body[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    fun objects(key: String): List<JsonObject> = (body[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    fun obj(key: String): JsonObject? = body[key] as? JsonObject

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun create(type: String, body: JsonObjectBuilder.() -> Unit = {}): Packet =
            Packet(id = System.currentTimeMillis(), type = type, body = buildJsonObject(body))

        fun parse(line: String): Packet {
            val root = runCatching { json.parseToJsonElement(line.trimEnd()).jsonObject }
                .getOrElse { throw ProtocolException("pacote inválido: ${it.message}") }
            val type = (root["type"] as? JsonPrimitive)?.contentOrNull
                ?: throw ProtocolException("pacote sem tipo")
            if (!isValidType(type)) throw ProtocolException("tipo fora do padrão: $type")
            val body = root["body"] as? JsonObject ?: throw ProtocolException("pacote sem corpo")
            return Packet(
                id = root["id"]?.asLong() ?: 0,
                type = type,
                body = body,
                payloadSize = root["payloadSize"]?.asLong(),
                payloadTransferInfo = root["payloadTransferInfo"] as? JsonObject,
            )
        }

        private val typePattern = Regex("^kdeconnect(\\.[a-z_]+)+$")

        fun isValidType(type: String): Boolean = typePattern.matches(type)
    }
}

internal fun JsonElement.asLong(): Long? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    return primitive.longOrNull ?: primitive.doubleOrNull?.toLong()
}

/** Atalho para quem lê objetos aninhados (`sinkList`, `messages`...). */
fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

fun JsonObject.long(key: String): Long? = this[key]?.asLong()

fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

fun JsonElement.primitiveContent(): String? = runCatching { jsonPrimitive.contentOrNull }.getOrNull()
