package br.com.capivapp.connect.plugin

import android.content.Context
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.IncomingPayload
import br.com.capivapp.connect.protocol.Packet

/** Strategy de um tipo de pacote. */
fun interface PacketHandler {
    fun handle(device: Device, packet: Packet, payload: IncomingPayload?)
}

/**
 * Uma função do Elo. Declara os tipos que recebe (cada um com seu [PacketHandler]) e os que
 * envia; o [PluginHost] junta tudo num mapa tipo → handler e nas capacidades da identidade.
 */
abstract class Plugin {
    abstract val key: String
    abstract val titleRes: Int
    abstract val descriptionRes: Int

    open val handlers: Map<String, PacketHandler> = emptyMap()
    open val outgoingTypes: Set<String> = emptySet()
    open val enabledByDefault: Boolean = true

    /** Permissões de tempo de execução que a função usa; pedidas só quando ela é usada. */
    open val permissions: List<String> = emptyList()

    /** O serviço subiu: registrar observadores do sistema. */
    open fun onStart(context: Context) {}

    open fun onStop(context: Context) {}

    /** Um aparelho pareado conectou (ou acabou de parear). */
    open fun onConnected(device: Device) {}

    open fun onDisconnected(device: Device) {}
}
