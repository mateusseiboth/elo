package br.com.capivapp.connect.plugin.systemvolume

import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.plugin.DeviceStates
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import br.com.capivapp.connect.protocol.bool
import br.com.capivapp.connect.protocol.long
import br.com.capivapp.connect.protocol.objects
import br.com.capivapp.connect.protocol.string
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put

data class Sink(
    val name: String,
    val description: String,
    val volume: Int,
    val maxVolume: Int,
    val muted: Boolean,
    val enabled: Boolean,
)

/** Volume das saídas de som do PC. */
class SystemVolumePlugin : Plugin() {
    override val key = "systemvolume"
    override val titleRes = R.string.plugin_systemvolume
    override val descriptionRes = R.string.plugin_systemvolume_description
    override val outgoingTypes = setOf(PacketTypes.SYSTEM_VOLUME_REQUEST)
    override val handlers = mapOf(PacketTypes.SYSTEM_VOLUME to PacketHandler { device, packet, _ -> onUpdate(device, packet) })

    val sinks = DeviceStates<List<Sink>>()

    override fun onConnected(device: Device) {
        device.send(Packet.create(PacketTypes.SYSTEM_VOLUME_REQUEST) { put("requestSinks", true) })
    }

    override fun onDisconnected(device: Device) = sinks.remove(device.id)

    private fun onUpdate(device: Device, packet: Packet) {
        if (packet.has("sinkList")) {
            sinks[device.id] = packet.body.objects("sinkList").mapNotNull(::toSink)
            return
        }
        val name = packet.string("name") ?: return
        sinks.update(device.id, ::emptyList) { list ->
            list.map { sink -> if (sink.name == name) merge(sink, packet) else sink.copy(enabled = sink.enabled && packet.bool("enabled") != true) }
        }
    }

    private fun merge(sink: Sink, packet: Packet) = sink.copy(
        volume = packet.int("volume") ?: sink.volume,
        muted = packet.bool("muted") ?: sink.muted,
        enabled = packet.bool("enabled") ?: sink.enabled,
    )

    private fun toSink(json: JsonObject): Sink? {
        val name = json.string("name") ?: return null
        return Sink(
            name = name,
            description = json.string("description") ?: name,
            volume = json.long("volume")?.toInt() ?: 0,
            maxVolume = json.long("maxVolume")?.toInt() ?: DEFAULT_MAX,
            muted = json.bool("muted") ?: false,
            enabled = json.bool("enabled") ?: false,
        )
    }

    fun setVolume(deviceId: String, sink: String, volume: Int) = request(deviceId) {
        put("name", sink)
        put("volume", volume)
    }

    fun setMuted(deviceId: String, sink: String, muted: Boolean) = request(deviceId) {
        put("name", sink)
        put("muted", muted)
    }

    fun setDefault(deviceId: String, sink: String) = request(deviceId) {
        put("name", sink)
        put("enabled", true)
    }

    private fun request(deviceId: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        Elo.registry.find(deviceId)?.send(Packet.create(PacketTypes.SYSTEM_VOLUME_REQUEST, body))
    }

    private companion object {
        const val DEFAULT_MAX = 65536
    }
}
