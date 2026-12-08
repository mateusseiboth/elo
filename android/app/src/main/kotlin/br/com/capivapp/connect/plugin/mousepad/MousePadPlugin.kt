package br.com.capivapp.connect.plugin.mousepad

import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.plugin.DeviceStates
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put

/** Botões que o touchpad sabe mandar. */
enum class MouseClick(val field: String) {
    SINGLE("singleclick"),
    DOUBLE("doubleclick"),
    MIDDLE("middleclick"),
    RIGHT("rightclick"),
    HOLD("singlehold"),
    RELEASE("singlerelease"),
}

/** Teclas especiais do protocolo (`specialKey`). */
object SpecialKeys {
    const val BACKSPACE = 1
    const val TAB = 2
    const val LEFT = 4
    const val UP = 5
    const val RIGHT = 6
    const val DOWN = 7
    const val HOME = 10
    const val END = 11
    const val ENTER = 12
    const val DELETE = 13
    const val ESCAPE = 14
}

/** O celular como touchpad e teclado do PC. */
class MousePadPlugin : Plugin() {
    override val key = "mousepad"
    override val titleRes = R.string.plugin_mousepad
    override val descriptionRes = R.string.plugin_mousepad_description
    override val outgoingTypes = setOf(PacketTypes.MOUSEPAD_REQUEST)
    override val handlers = mapOf(
        PacketTypes.MOUSEPAD_KEYBOARD_STATE to PacketHandler { device, packet, _ ->
            keyboardReady[device.id] = packet.bool("state") ?: false
        },
        PacketTypes.MOUSEPAD_ECHO to PacketHandler { _, _, _ -> },
    )

    val keyboardReady = DeviceStates<Boolean>()

    override fun onDisconnected(device: Device) = keyboardReady.remove(device.id)

    fun move(deviceId: String, dx: Float, dy: Float) = send(deviceId) {
        put("dx", dx.toDouble())
        put("dy", dy.toDouble())
    }

    fun scroll(deviceId: String, dx: Float, dy: Float) = send(deviceId) {
        put("dx", dx.toDouble())
        put("dy", dy.toDouble())
        put("scroll", true)
    }

    fun click(deviceId: String, click: MouseClick) = send(deviceId) { put(click.field, true) }

    fun typeText(deviceId: String, text: String) = send(deviceId) { put("key", text) }

    fun pressSpecial(deviceId: String, code: Int) = send(deviceId) { put("specialKey", code) }

    private fun send(deviceId: String, body: JsonObjectBuilder.() -> Unit) {
        Elo.registry.find(deviceId)?.send(Packet.create(PacketTypes.MOUSEPAD_REQUEST, body))
    }
}
