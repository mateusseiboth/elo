package br.com.capivapp.connect.plugin.runcommand

import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.plugin.DeviceStates
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import br.com.capivapp.connect.protocol.string
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

data class RemoteCommand(val key: String, val name: String, val command: String)

data class CommandOutput(val lines: List<String> = emptyList(), val finished: Boolean = false, val success: Boolean? = null)

/** Lista e dispara os comandos que o PC configurou. */
class RunCommandPlugin : Plugin() {
    override val key = "runcommand"
    override val titleRes = R.string.plugin_runcommand
    override val descriptionRes = R.string.plugin_runcommand_description
    override val outgoingTypes = setOf(PacketTypes.RUN_COMMAND_REQUEST)
    override val handlers = mapOf(
        PacketTypes.RUN_COMMAND to PacketHandler { device, packet, _ -> onCommandList(device, packet) },
        PacketTypes.RUN_COMMAND_OUTPUT to PacketHandler { device, packet, _ -> onOutput(device, packet) },
    )

    val commands = DeviceStates<List<RemoteCommand>>()
    val output = DeviceStates<CommandOutput>()

    override fun onConnected(device: Device) {
        device.send(Packet.create(PacketTypes.RUN_COMMAND_REQUEST) { put("requestCommandList", true) })
    }

    override fun onDisconnected(device: Device) = commands.remove(device.id)

    private fun onCommandList(device: Device, packet: Packet) {
        val raw = packet.string("commandList") ?: return
        val parsed = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        commands[device.id] = parsed.mapNotNull { (key, value) -> toCommand(key, value as? JsonObject) }.sortedBy { it.name }
    }

    private fun toCommand(key: String, value: JsonObject?): RemoteCommand? {
        val name = value?.string("name") ?: return null
        return RemoteCommand(key, name, value.string("command").orEmpty())
    }

    private fun onOutput(device: Device, packet: Packet) {
        val started = packet.bool("commandStarted") == true
        val finished = packet.bool("commandFinished") == true
        val lines = packet.strings("stdout") + packet.strings("stderr")
        output.update(device.id, ::CommandOutput) { current ->
            val base = if (started) CommandOutput() else current
            base.copy(
                lines = (base.lines + lines).takeLast(MAX_LINES),
                finished = finished || base.finished,
                success = packet.bool("success") ?: base.success,
            )
        }
    }

    fun run(deviceId: String, commandKey: String) {
        output.remove(deviceId)
        Elo.registry.find(deviceId)?.send(Packet.create(PacketTypes.RUN_COMMAND_REQUEST) { put("key", commandKey) })
    }

    private companion object {
        const val MAX_LINES = 200
    }
}
