package app.elo.android.plugin

import app.elo.android.Elo
import app.elo.android.device.Device
import app.elo.protocol.Packet

/** Envia o pacote para todo pareado conectado que aceita o tipo. */
fun sendToAll(packet: Packet) = Elo.registry.connectedPaired().forEach { it.send(packet) }

/** Pareados conectados que aceitam o tipo. */
fun devicesAccepting(type: String): List<Device> = Elo.registry.connectedPaired().filter { it.canReceive(type) }
