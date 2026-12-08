package br.com.capivapp.connect.plugin.battery

import br.com.capivapp.connect.core.runQuietly
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.plugin.DeviceStates
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.plugin.sendToAll
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.serialization.json.put

data class BatteryStatus(val charge: Int, val isCharging: Boolean) {
    val hasBattery: Boolean
        get() = charge >= 0
}

/** Envia a bateria do celular e mostra a do PC. */
class BatteryPlugin(private val context: Context) : Plugin() {
    override val key = "battery"
    override val titleRes = R.string.plugin_battery
    override val descriptionRes = R.string.plugin_battery_description
    override val outgoingTypes = setOf(PacketTypes.BATTERY)
    override val handlers = mapOf(
        PacketTypes.BATTERY to PacketHandler { device, packet, _ -> onRemoteBattery(device, packet) },
        PacketTypes.BATTERY_REQUEST to PacketHandler { device, _, _ -> sendLocal(device) },
    )

    val remote = DeviceStates<BatteryStatus>()

    @Volatile private var local: BatteryStatus? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onBatteryChanged(intent)
    }

    override fun onStart(context: Context) {
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::onBatteryChanged)
    }

    override fun onStop(context: Context) {
        runQuietly { context.unregisterReceiver(receiver) }
    }

    override fun onConnected(device: Device) = sendLocal(device)

    override fun onDisconnected(device: Device) = remote.remove(device.id)

    private fun onBatteryChanged(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val status = BatteryStatus(if (level < 0) -1 else level * 100 / scale, plugged)
        if (status == local) return
        local = status
        sendToAll(buildPacket(status))
    }

    private fun sendLocal(device: Device) {
        val status = local ?: readNow() ?: return
        device.send(buildPacket(status))
    }

    private fun readNow(): BatteryStatus? {
        val manager = context.getSystemService(BatteryManager::class.java)
        val charge = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return BatteryStatus(charge, manager.isCharging).also { local = it }
    }

    private fun buildPacket(status: BatteryStatus): Packet = Packet.create(PacketTypes.BATTERY) {
        put("currentCharge", status.charge)
        put("isCharging", status.isCharging)
        put("thresholdEvent", if (status.charge in 0..LOW_THRESHOLD && !status.isCharging) 1 else 0)
    }

    private fun onRemoteBattery(device: Device, packet: Packet) {
        val charge = packet.int("currentCharge") ?: return
        remote[device.id] = BatteryStatus(charge, packet.bool("isCharging") ?: false)
    }

    private companion object {
        const val LOW_THRESHOLD = 15
    }
}
