package br.com.capivapp.connect.plugin

import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.protocol.Packet

/** Envia o pacote para todo pareado conectado que aceita o tipo. */
fun sendToAll(packet: Packet) = Elo.registry.connectedPaired().forEach { it.send(packet) }

/** Pareados conectados que aceitam o tipo. */
fun devicesAccepting(type: String): List<Device> = Elo.registry.connectedPaired().filter { it.canReceive(type) }
