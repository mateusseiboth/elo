package br.com.capivapp.connect.plugin.screen

import br.com.capivapp.connect.core.AppLocale
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.link.OutgoingPayload
import br.com.capivapp.connect.link.PayloadListener
import br.com.capivapp.connect.stream.H264Encoder
import br.com.capivapp.connect.stream.ScreenMetrics
import br.com.capivapp.connect.stream.StreamPipe
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/** Captura a tela num display virtual ligado ao encoder H.264 e transmite pelo payload `-1`. */
class ScreenStreamService : Service() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var encoder: H264Encoder? = null
    private var request: ScreenRequest? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val pending = current ?: return stopNow()
        val data = consent ?: return stopNow()
        // O Android 14+ exige o serviço em primeiro plano antes de pegar a projeção.
        startForeground(NOTIFICATION_ID, buildNotification(pending), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        if (request == null) begin(pending, data)
        return START_NOT_STICKY
    }

    private fun stopNow(): Int {
        stopSelf()
        return START_NOT_STICKY
    }

    private fun begin(pending: ScreenRequest, data: Intent) {
        request = pending
        activeDevice = pending.deviceId
        val manager = getSystemService(MediaProjectionManager::class.java)
        val captured = runCatching { manager.getMediaProjection(android.app.Activity.RESULT_OK, data) }.getOrNull() ?: return run { stopSelf() }
        projection = captured
        captured.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stopSelf()
        }, Handler(Looper.getMainLooper()))
        val (width, height, density) = captureSize(pending.maxSize)
        val device = Elo.registry.find(pending.deviceId) ?: return run { stopSelf() }
        val pipe = StreamPipe()
        val created = runCatching { H264Encoder(width, height, FPS, pending.bitrate, pipe).also { it.start() } }.getOrNull()
            ?: return run { stopSelf() }
        encoder = created
        display = captured.createVirtualDisplay("elo-screen", width, height, density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, created.inputSurface, null, null)
        val packet = Packet.create(PacketTypes.ELO_SCREEN) {
            put("streaming", true)
            put("codec", "h264")
            put("width", width)
            put("height", height)
        }
        val listener = object : PayloadListener {
            override fun onFinished() = stopSelf()
            override fun onFailed(error: Throwable) = stopSelf()
        }
        device.sendWithPayload(packet, OutgoingPayload(-1) { pipe }, listener)
    }

    /** Lado maior limitado a `maxSize`, dimensões pares (exigência do encoder). */
    private fun captureSize(maxSize: Int): Triple<Int, Int, Int> {
        val metrics = resources.displayMetrics
        val bounds = ScreenMetrics.realSize(this)
        val scale = minOf(1f, maxSize.toFloat() / maxOf(bounds.first, bounds.second))
        val width = ((bounds.first * scale).roundToInt() / 2) * 2
        val height = ((bounds.second * scale).roundToInt() / 2) * 2
        return Triple(width, height, metrics.densityDpi)
    }

    private fun buildNotification(pending: ScreenRequest): Notification {
        val stop = Notifier.serviceIntent(this, NOTIFICATION_ID, Intent(this, ScreenStreamService::class.java).setAction(ACTION_STOP))
        return Notification.Builder(this, NotificationChannels.REQUESTS)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(getString(R.string.screen_streaming_title))
            .setContentText(getString(R.string.screen_streaming_text, pending.deviceName))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.action_stop), stop).build())
            .build()
    }

    override fun onDestroy() {
        display?.release()
        encoder?.stop()
        projection?.stop()
        request?.let { Elo.plugins.get<ScreenPlugin>().sendStopped(it.deviceId) }
        activeDevice = null
        current = null
        consent = null
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 12
        private const val FPS = 30
        private const val ACTION_STOP = "br.com.capivapp.connect.SCREEN_STOP"

        @Volatile var activeDevice: String? = null
            private set
        @Volatile private var current: ScreenRequest? = null
        @Volatile private var consent: Intent? = null

        fun start(context: Context, request: ScreenRequest, resultCode: Int, data: Intent) {
            if (resultCode != android.app.Activity.RESULT_OK) return
            current = request
            consent = data
            ContextCompat.startForegroundService(context, Intent(context, ScreenStreamService::class.java))
        }

        fun stop(context: Context) {
            if (activeDevice == null) return
            context.startService(Intent(context, ScreenStreamService::class.java).setAction(ACTION_STOP))
        }
    }
}
