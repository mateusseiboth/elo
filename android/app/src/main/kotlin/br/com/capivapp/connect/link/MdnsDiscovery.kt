package br.com.capivapp.connect.link

import br.com.capivapp.connect.core.runQuietly
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import br.com.capivapp.connect.protocol.PROTOCOL_VERSION
import java.net.InetAddress
import java.util.ArrayDeque

/**
 * Anúncio e descoberta mDNS `_kdeconnect._udp`. Ao achar alguém mandamos nosso anúncio UDP
 * direto para o endereço resolvido, como o KDE Connect faz: o outro lado então conecta.
 */
class MdnsDiscovery(
    context: Context,
    private val deviceId: String,
    private val onPeerFound: (InetAddress) -> Unit,
) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    @Synchronized
    fun start(tcpPort: Int) {
        register(tcpPort)
        discover()
    }

    @Synchronized
    fun stop() {
        registration?.let { runQuietly { nsd.unregisterService(it) } }
        discovery?.let { runQuietly { nsd.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
        pending.clear()
    }

    @Synchronized
    fun restartDiscovery() {
        discovery?.let { runQuietly { nsd.stopServiceDiscovery(it) } }
        discovery = null
        discover()
    }

    private fun register(tcpPort: Int) {
        if (registration != null) return
        val info = NsdServiceInfo().apply {
            serviceName = deviceId
            serviceType = SERVICE_TYPE
            port = tcpPort
            setAttribute("id", deviceId)
            setAttribute("protocol", PROTOCOL_VERSION.toString())
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                Log.w(TAG, "registro mDNS falhou: $errorCode")
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo?) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) = Unit
        }
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onSuccess { registration = listener }
    }

    private fun discover() {
        if (discovery != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String?) = Unit
            override fun onDiscoveryStopped(serviceType: String?) = Unit
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                Log.w(TAG, "descoberta mDNS falhou: $errorCode")
            }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo?) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceName == deviceId) return
                enqueue(serviceInfo)
            }
        }
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onSuccess { discovery = listener }
    }

    /** O NsdManager só resolve um serviço por vez. */
    @Synchronized
    private fun enqueue(info: NsdServiceInfo) {
        pending.add(info)
        resolveNext()
    }

    @Synchronized
    private fun resolveNext() {
        if (resolving) return
        val next = pending.poll() ?: return
        resolving = true
        @Suppress("DEPRECATION")
        nsd.resolveService(next, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) = onResolved(null)

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) = onResolved(serviceInfo)
        })
    }

    private fun onResolved(info: NsdServiceInfo?) {
        @Suppress("DEPRECATION")
        info?.host?.let(onPeerFound)
        synchronized(this) { resolving = false }
        resolveNext()
    }

    private companion object {
        const val TAG = "Elo/Mdns"
        const val SERVICE_TYPE = "_kdeconnect._udp"
    }
}
