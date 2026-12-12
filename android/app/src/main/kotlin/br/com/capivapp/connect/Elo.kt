package br.com.capivapp.connect

import android.annotation.SuppressLint
import android.content.Context
import br.com.capivapp.connect.core.CertificateManager
import br.com.capivapp.connect.core.LocalDevice
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Onboarding
import br.com.capivapp.connect.core.TrustStore
import br.com.capivapp.connect.device.DeviceRegistry
import br.com.capivapp.connect.link.LanLinkProvider
import br.com.capivapp.connect.plugin.PluginFactory
import br.com.capivapp.connect.plugin.PluginHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Raiz das dependências do app. Só guarda o contexto da aplicação, que vive o mesmo tempo que
 * o processo; por isso o aviso de vazamento de memória não se aplica. Tudo é criado uma vez, no `Application`, e o serviço em
 * primeiro plano só liga e desliga a rede.
 */
@SuppressLint("StaticFieldLeak")
object Elo {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var context: Context
        private set
    lateinit var localDevice: LocalDevice
        private set
    lateinit var onboarding: Onboarding
        private set
    lateinit var certificates: CertificateManager
        private set
    lateinit var trustStore: TrustStore
        private set
    lateinit var plugins: PluginHost
        private set
    lateinit var registry: DeviceRegistry
        private set
    lateinit var links: LanLinkProvider
        private set

    fun init(app: Context) {
        context = app.applicationContext
        NotificationChannels.create(context)
        localDevice = LocalDevice(context)
        onboarding = Onboarding(context)
        certificates = CertificateManager(context, localDevice.deviceId)
        trustStore = TrustStore(context)
        plugins = PluginHost(context, PluginFactory.create(context))
        registry = DeviceRegistry(context, trustStore, plugins)
        links = LanLinkProvider(context, localDevice, certificates, trustStore, registry)
    }
}
