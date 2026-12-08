package br.com.capivapp.connect.plugin

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.IncomingPayload
import br.com.capivapp.connect.protocol.Packet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Junta os plugins ligados num mapa tipo de pacote → handler. */
class PluginHost(private val context: Context, val all: List<Plugin>) {
    private val prefs = context.getSharedPreferences("elo_plugins", Context.MODE_PRIVATE)
    private val byKey = all.associateBy { it.key }

    @Volatile private var router: Map<String, PacketHandler> = buildRouter()
    @Volatile private var started = false

    private val _enabled = MutableStateFlow(enabledKeys())
    val enabled: StateFlow<Set<String>> = _enabled.asStateFlow()

    inline fun <reified T : Plugin> get(): T = all.filterIsInstance<T>().first()

    fun isEnabled(key: String): Boolean = prefs.getBoolean(key, byKey[key]?.enabledByDefault ?: false)

    fun setEnabled(key: String, on: Boolean) {
        val plugin = byKey[key] ?: return
        prefs.edit { putBoolean(key, on) }
        router = buildRouter()
        _enabled.value = enabledKeys()
        toggleRunning(plugin, on)
        Elo.registry.reconnectAll()
    }

    private fun toggleRunning(plugin: Plugin, on: Boolean) {
        if (!started) return
        if (on) plugin.onStart(context) else plugin.onStop(context)
    }

    private fun enabledPlugins(): List<Plugin> = all.filter { isEnabled(it.key) }

    private fun enabledKeys(): Set<String> = enabledPlugins().map { it.key }.toSet()

    private fun buildRouter(): Map<String, PacketHandler> =
        enabledPlugins().flatMap { it.handlers.entries }.associate { it.key to it.value }

    fun incomingCapabilities(): List<String> = router.keys.sorted()

    fun outgoingCapabilities(): List<String> = enabledPlugins().flatMap { it.outgoingTypes }.distinct().sorted()

    fun dispatch(device: Device, packet: Packet, payload: IncomingPayload?) {
        val handler = router[packet.type]
        if (handler == null) {
            Log.d(TAG, "sem handler para ${packet.type}")
            return
        }
        handler.handle(device, packet, payload)
    }

    fun start() {
        started = true
        enabledPlugins().forEach { plugin -> guard(plugin) { plugin.onStart(context) } }
    }

    fun stop() {
        started = false
        enabledPlugins().forEach { plugin -> guard(plugin) { plugin.onStop(context) } }
    }

    fun onConnected(device: Device) = enabledPlugins().forEach { plugin -> guard(plugin) { plugin.onConnected(device) } }

    fun onDisconnected(device: Device) = enabledPlugins().forEach { plugin -> guard(plugin) { plugin.onDisconnected(device) } }

    private fun guard(plugin: Plugin, block: () -> Unit) {
        runCatching(block).onFailure { Log.e(TAG, "erro no plugin ${plugin.key}", it) }
    }

    private companion object {
        const val TAG = "Elo/Plugins"
    }
}
