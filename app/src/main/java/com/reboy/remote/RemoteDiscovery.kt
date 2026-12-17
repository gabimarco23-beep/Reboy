package com.reboy.remote

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * Cherche les PC où ReBoy Remote est ouvert : message « RBRM? » envoyé en diffusion sur chaque
 * réseau du téléphone (Wi-Fi, partage de connexion USB…), les PC répondent « RBRM! » + port + nom.
 */
object RemoteDiscovery {

    /** Bloquant (à appeler hors du fil de l'interface). */
    fun scan(timeoutMs: Int = 1200): List<RemoteTarget.Network> {
        val found = linkedMapOf<String, RemoteTarget.Network>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
        val v4 = interfaces.flatMap { nif -> nif.interfaceAddresses.filter { it.address is Inet4Address }.map { nif to it } }
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 200
            val ask = RemoteProtocol.DISCOVERY_ASK
            val targets = v4.mapNotNull { it.second.broadcast } + InetAddress.getByName("255.255.255.255")
            repeat(2) {
                for (b in targets.distinct()) {
                    runCatching { socket.send(DatagramPacket(ask, ask.size, b, RemoteProtocol.DISCOVERY_PORT)) }
                }
                val until = System.currentTimeMillis() + timeoutMs / 2
                val buf = ByteArray(300)
                while (System.currentTimeMillis() < until) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    } catch (_: Exception) {
                        break
                    }
                    val data = packet.data.copyOf(packet.length)
                    val answer = RemoteProtocol.DISCOVERY_ANSWER
                    if (data.size < answer.size + 2 || !data.copyOf(answer.size).contentEquals(answer)) continue
                    val port = (data[answer.size].toInt() and 0xff) or ((data[answer.size + 1].toInt() and 0xff) shl 8)
                    val name = String(data, answer.size + 2, data.size - answer.size - 2, Charsets.UTF_8).ifBlank { "PC" }
                    val host = packet.address.hostAddress ?: continue
                    val usb = v4.firstOrNull { (_, ia) -> sameSubnet(ia, packet.address) }?.first?.name?.let(::isUsbInterface) ?: false
                    found[host] = RemoteTarget.Network(host, port, name, viaUsb = usb)
                }
            }
        }
        return found.values.toList()
    }

    private fun isUsbInterface(name: String) = name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("ncm")

    private fun sameSubnet(ia: InterfaceAddress, other: InetAddress): Boolean {
        val a = ia.address.address
        val b = other.address
        if (a.size != 4 || b.size != 4) return false
        val bits = ia.networkPrefixLength.toInt().coerceIn(0, 32)
        val mask = if (bits == 0) 0 else (-1 shl (32 - bits))
        fun packed(bytes: ByteArray) = bytes.fold(0) { acc, x -> (acc shl 8) or (x.toInt() and 0xff) }
        return (packed(a) and mask) == (packed(b) and mask)
    }
}
