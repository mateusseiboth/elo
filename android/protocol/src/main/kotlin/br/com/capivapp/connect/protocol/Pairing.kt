package br.com.capivapp.connect.protocol

import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest
import kotlin.math.abs

/** Diferença máxima de relógio aceita num pedido de pareamento. */
private const val MAX_CLOCK_SKEW_SECONDS = 30L * 60

sealed interface PairState {
    data object NotPaired : PairState

    /** Nós pedimos e aguardamos a resposta. */
    data class Requested(val timestamp: Long) : PairState

    /** O outro pediu e aguardamos o usuário. */
    data class RequestedByPeer(val timestamp: Long) : PairState

    data object Paired : PairState

    /** Timestamp do pareamento em curso, usado no código de verificação. */
    val pendingTimestamp: Long?
        get() = when (this) {
            is Requested -> timestamp
            is RequestedByPeer -> timestamp
            NotPaired, Paired -> null
        }
}

sealed interface PairMessage {
    data class Request(val timestamp: Long) : PairMessage

    data object Accept : PairMessage

    data object Reject : PairMessage

    companion object {
        fun fromPacket(packet: Packet): PairMessage? {
            if (!packet.isType(PacketTypes.PAIR)) return null
            val wantsPair = packet.bool("pair") ?: return null
            if (!wantsPair) return Reject
            return packet.long("timestamp")?.let(::Request) ?: Accept
        }
    }
}

/** O que o pacote recebido significa para quem está acima (UI, guarda de confiança). */
enum class PairOutcome {
    NOTHING,
    INCOMING_REQUEST,

    /** Estava pareado e o outro pediu de novo: descartar a confiança antiga e perguntar. */
    UNPAIRED_AND_REQUESTED,
    PAIRED,
    REJECTED,
    UNPAIRED,
    CLOCK_SKEW,
}

/** Transições iguais às do `PairingHandler` do kdeconnect-kde (e do `elo-protocol` em Rust). */
fun applyPairMessage(state: PairState, message: PairMessage, now: Long): Pair<PairState, PairOutcome> = when (state) {
    is PairState.Requested -> when (message) {
        is PairMessage.Request, PairMessage.Accept -> PairState.Paired to PairOutcome.PAIRED
        PairMessage.Reject -> PairState.NotPaired to PairOutcome.REJECTED
    }
    is PairState.RequestedByPeer -> when (message) {
        is PairMessage.Request, PairMessage.Accept -> state to PairOutcome.NOTHING
        PairMessage.Reject -> PairState.NotPaired to PairOutcome.REJECTED
    }
    PairState.Paired -> when (message) {
        is PairMessage.Request -> receiveRequestWhilePaired(message.timestamp, now)
        PairMessage.Accept -> state to PairOutcome.NOTHING
        PairMessage.Reject -> PairState.NotPaired to PairOutcome.UNPAIRED
    }
    PairState.NotPaired -> when (message) {
        is PairMessage.Request -> receiveRequest(message.timestamp, now)
        PairMessage.Accept, PairMessage.Reject -> state to PairOutcome.NOTHING
    }
}

private fun receiveRequestWhilePaired(timestamp: Long, now: Long): Pair<PairState, PairOutcome> {
    val (next, outcome) = receiveRequest(timestamp, now)
    val mapped = when (outcome) {
        PairOutcome.INCOMING_REQUEST -> PairOutcome.UNPAIRED_AND_REQUESTED
        PairOutcome.CLOCK_SKEW -> PairOutcome.UNPAIRED
        else -> outcome
    }
    return next to mapped
}

private fun receiveRequest(timestamp: Long, now: Long): Pair<PairState, PairOutcome> {
    if (!isPairTimestampFresh(timestamp, now)) return PairState.NotPaired to PairOutcome.CLOCK_SKEW
    return PairState.RequestedByPeer(timestamp) to PairOutcome.INCOMING_REQUEST
}

fun isPairTimestampFresh(timestamp: Long, now: Long): Boolean = abs(now - timestamp) <= MAX_CLOCK_SKEW_SECONDS

fun buildPairRequest(timestamp: Long): Packet = Packet.create(PacketTypes.PAIR) {
    put("pair", JsonPrimitive(true))
    put("timestamp", JsonPrimitive(timestamp))
}

fun buildPairResponse(accepted: Boolean): Packet = Packet.create(PacketTypes.PAIR) { put("pair", JsonPrimitive(accepted)) }

/**
 * Código de 8 dígitos que os dois aparelhos mostram durante o pareamento.
 *
 * As chaves são o SPKI DER (`PublicKey.encoded`). A maior (comparação de bytes sem sinal) vai
 * primeiro, como no kdeconnect-kde e no kdeconnect-android.
 */
fun verificationKey(localPublicKey: ByteArray, remotePublicKey: ByteArray, timestamp: Long): String {
    val localFirst = compareUnsigned(localPublicKey, remotePublicKey) >= 0
    val first = if (localFirst) localPublicKey else remotePublicKey
    val second = if (localFirst) remotePublicKey else localPublicKey
    val digest = MessageDigest.getInstance("SHA-256").apply {
        update(first)
        update(second)
        update(timestamp.toString().toByteArray(Charsets.US_ASCII))
    }.digest()
    return digest.take(4).joinToString("") { "%02X".format(it.toInt() and 0xFF) }
}

/** Ordem lexicográfica de bytes sem sinal; o prefixo menor vem antes. */
fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
    val firstDifference = a.indices.firstOrNull { it < b.size && a[it] != b[it] }
        ?: return a.size.compareTo(b.size)
    return (a[firstDifference].toInt() and 0xFF).compareTo(b[firstDifference].toInt() and 0xFF)
}
