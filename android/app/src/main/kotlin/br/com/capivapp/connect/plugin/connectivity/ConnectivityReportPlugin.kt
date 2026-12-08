package br.com.capivapp.connect.plugin.connectivity

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.plugin.sendToAll
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Informa ao PC o sinal da operadora de cada chip. */
class ConnectivityReportPlugin(private val context: Context) : Plugin() {
    override val key = "connectivity_report"
    override val titleRes = R.string.plugin_connectivity
    override val descriptionRes = R.string.plugin_connectivity_description
    override val permissions = listOf(Manifest.permission.READ_PHONE_STATE)
    override val outgoingTypes = setOf(PacketTypes.CONNECTIVITY_REPORT)
    override val handlers = mapOf(
        PacketTypes.CONNECTIVITY_REPORT_REQUEST to PacketHandler { device, _, _ -> device.send(buildPacket()) },
    )

    private var poller: Job? = null
    @Volatile private var lastReport: JsonObject? = null

    override fun onStart(context: Context) {
        poller?.cancel()
        poller = Elo.scope.launch {
            while (isActive) {
                sendIfChanged()
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    override fun onStop(context: Context) {
        poller?.cancel()
    }

    override fun onConnected(device: Device) {
        device.send(buildPacket())
    }

    private fun sendIfChanged() {
        val packet = buildPacket()
        if (packet.body == lastReport) return
        lastReport = packet.body
        sendToAll(packet)
    }

    private fun buildPacket(): Packet = Packet(
        id = System.currentTimeMillis(),
        type = PacketTypes.CONNECTIVITY_REPORT,
        body = buildJsonObject { put("signalStrengths", readSignals()) },
    )

    @SuppressLint("MissingPermission")
    private fun readSignals(): JsonObject {
        if (!hasPermission()) return JsonObject(emptyMap())
        val subscriptions = runCatching {
            context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList
        }.getOrNull().orEmpty()
        val telephony = context.getSystemService(TelephonyManager::class.java)
        return buildJsonObject {
            subscriptions.forEach { info ->
                val manager = telephony.createForSubscriptionId(info.subscriptionId)
                putJsonObject(info.subscriptionId.toString()) {
                    put("networkType", networkTypeName(runCatching { manager.dataNetworkType }.getOrDefault(0)))
                    put("signalStrength", manager.signalStrength?.level ?: 0)
                    put("name", info.displayName?.toString())
                    put("slot", info.simSlotIndex + 1)
                }
            }
        }
    }

    private fun hasPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    private fun networkTypeName(type: Int): String = NETWORK_NAMES[type] ?: "Unknown"

    private companion object {
        const val POLL_INTERVAL_MS = 30_000L

        // Tipos antigos (CDMA, EVDO) continuam existindo em aparelhos de algumas operadoras.
        @Suppress("DEPRECATION")
        val NETWORK_NAMES = mapOf(
            TelephonyManager.NETWORK_TYPE_GSM to "GSM",
            TelephonyManager.NETWORK_TYPE_CDMA to "CDMA",
            TelephonyManager.NETWORK_TYPE_1xRTT to "CDMA",
            TelephonyManager.NETWORK_TYPE_IDEN to "iDEN",
            TelephonyManager.NETWORK_TYPE_UMTS to "UMTS",
            TelephonyManager.NETWORK_TYPE_TD_SCDMA to "UMTS",
            TelephonyManager.NETWORK_TYPE_EVDO_0 to "CDMA2000",
            TelephonyManager.NETWORK_TYPE_EVDO_A to "CDMA2000",
            TelephonyManager.NETWORK_TYPE_EVDO_B to "CDMA2000",
            TelephonyManager.NETWORK_TYPE_EHRPD to "CDMA2000",
            TelephonyManager.NETWORK_TYPE_EDGE to "EDGE",
            TelephonyManager.NETWORK_TYPE_GPRS to "GPRS",
            TelephonyManager.NETWORK_TYPE_HSDPA to "HSPA",
            TelephonyManager.NETWORK_TYPE_HSUPA to "HSPA",
            TelephonyManager.NETWORK_TYPE_HSPA to "HSPA",
            TelephonyManager.NETWORK_TYPE_HSPAP to "HSPA",
            TelephonyManager.NETWORK_TYPE_LTE to "LTE",
            TelephonyManager.NETWORK_TYPE_IWLAN to "LTE",
            TelephonyManager.NETWORK_TYPE_NR to "5G",
        )
    }
}
