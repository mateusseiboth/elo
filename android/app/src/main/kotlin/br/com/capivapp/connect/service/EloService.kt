package br.com.capivapp.connect.service

import br.com.capivapp.connect.core.AppLocale
import br.com.capivapp.connect.core.runQuietly
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.IBinder
import androidx.core.content.ContextCompat
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.ui.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Serviço em primeiro plano (`connectedDevice`) que mantém a rede do Elo de pé: descoberta,
 * conexões e plugins. Os dados ficam no [Elo]; aqui só ligamos e desligamos.
 */
class EloService : Service() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    private var multicastLock: WifiManager.MulticastLock? = null
    private var retryJob: Job? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = Elo.links.refresh()

        override fun onLost(network: Network) = Elo.links.refresh()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        multicastLock = getSystemService(WifiManager::class.java).createMulticastLock("elo").apply {
            setReferenceCounted(false)
            acquire()
        }
        Elo.scope.launch { Elo.links.start() }
        Elo.plugins.start()
        registerNetworkCallback()
        retryJob = Elo.scope.launch { retryPairedDevices() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_REFRESH) Elo.links.refresh()
        return START_STICKY
    }

    override fun onDestroy() {
        retryJob?.cancel()
        runQuietly { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        Elo.plugins.stop()
        Elo.links.stop()
        multicastLock?.release()
        super.onDestroy()
    }

    private fun registerNetworkCallback() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        runQuietly { getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, networkCallback) }
    }

    /** Enquanto houver pareado longe, anunciamos de tempos em tempos para ele achar a gente. */
    private suspend fun retryPairedDevices() {
        while (true) {
            delay(RETRY_INTERVAL_MS)
            val hasMissing = Elo.registry.snapshots.value.any { it.isPaired && !it.isReachable }
            if (hasMissing) Elo.links.broadcastIdentity()
        }
    }

    /**
     * O Android exige notificação para o serviço em primeiro plano; sem o serviço, a conexão com o
     * PC cai em minutos. Ela é postada uma vez só (nada de "Conectado a 1 PC" a cada mudança), no
     * canal de importância mínima, pode ser dispensada e o canal pode ser desligado nas
     * Configurações do app sem parar o serviço.
     */
    private fun buildNotification(): Notification =
        Notification.Builder(this, NotificationChannels.SERVICE)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(getString(R.string.app_name))
            .setOngoing(false)
            .setShowWhen(false)
            .setContentIntent(Notifier.activityIntent(this, 0, Intent(this, MainActivity::class.java)))
            .build()

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val RETRY_INTERVAL_MS = 60_000L
        private const val ACTION_REFRESH = "br.com.capivapp.connect.REFRESH"

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, EloService::class.java))

        fun refresh(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, EloService::class.java).setAction(ACTION_REFRESH))
    }
}
