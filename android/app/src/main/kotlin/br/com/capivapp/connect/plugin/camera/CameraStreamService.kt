package br.com.capivapp.connect.plugin.camera

import br.com.capivapp.connect.core.AppLocale
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.link.OutgoingPayload
import br.com.capivapp.connect.link.PayloadListener
import br.com.capivapp.connect.stream.H264Encoder
import br.com.capivapp.connect.stream.StreamPipe
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.put

/**
 * Transmissão da câmera em H.264 (Annex-B) pelo payload `-1`. Serviço em primeiro plano do tipo
 * câmera, para continuar com a tela apagada; o CameraX segue o ciclo de vida do serviço.
 */
class CameraStreamService : LifecycleService() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    private var encoder: H264Encoder? = null
    private var provider: ProcessCameraProvider? = null
    private var request: CameraRequest? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val pending = current ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground(buildNotification(pending))
        if (request == null) begin(pending)
        return START_NOT_STICKY
    }

    /** O tipo câmera só existe a partir do Android 11. */
    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
            return
        }
        startForeground(NOTIFICATION_ID, notification)
    }

    private fun begin(pending: CameraRequest) {
        request = pending
        activeDevice = pending.deviceId
        _streaming.value = true
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({ bind(future.get(), pending) }, ContextCompat.getMainExecutor(this))
    }

    private fun bind(cameraProvider: ProcessCameraProvider, pending: CameraRequest) {
        provider = cameraProvider
        val selector = if (pending.front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val resolution = ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(Size(pending.width, pending.height), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
            .build()
        val preview = Preview.Builder().setResolutionSelector(resolution).build()
        preview.setSurfaceProvider(ContextCompat.getMainExecutor(this)) { surfaceRequest ->
            encoder?.let { existing ->
                surfaceRequest.provideSurface(existing.inputSurface, ContextCompat.getMainExecutor(this)) { }
                return@setSurfaceProvider
            }
            val size = surfaceRequest.resolution
            val started = startEncoder(pending, size.width, size.height) ?: run {
                surfaceRequest.willNotProvideSurface()
                stopSelf()
                return@setSurfaceProvider
            }
            surfaceRequest.provideSurface(started.inputSurface, ContextCompat.getMainExecutor(this)) { }
        }
        runCatching {
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(this, selector, preview)
        }.onFailure {
            Log.e(TAG, "câmera indisponível", it)
            stopSelf()
        }
    }

    private fun startEncoder(pending: CameraRequest, width: Int, height: Int): H264Encoder? {
        val device = Elo.registry.find(pending.deviceId) ?: return null
        val pipe = StreamPipe()
        val created = runCatching {
            H264Encoder(width, height, pending.fps, bitrateFor(width, height, pending.fps), pipe).also { it.start() }
        }.getOrNull() ?: return null
        encoder = created
        val packet = Packet.create(PacketTypes.ELO_CAMERA) {
            put("streaming", true)
            put("codec", "h264")
            put("width", width)
            put("height", height)
            put("fps", pending.fps)
        }
        val listener = object : PayloadListener {
            override fun onFinished() = stopSelf()
            override fun onFailed(error: Throwable) = stopSelf()
        }
        device.sendWithPayload(packet, OutgoingPayload(-1) { pipe }, listener)
        return created
    }

    private fun bitrateFor(width: Int, height: Int, fps: Int): Int = (width * height * fps / 10).coerceIn(1_000_000, 12_000_000)

    private fun buildNotification(pending: CameraRequest): Notification {
        val stop = Notifier.serviceIntent(this, NOTIFICATION_ID, Intent(this, CameraStreamService::class.java).setAction(ACTION_STOP))
        return Notification.Builder(this, NotificationChannels.REQUESTS)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(getString(R.string.camera_streaming_title))
            .setContentText(getString(R.string.camera_streaming_text, pending.deviceName))
            .setOngoing(true)
            .setContentIntent(Notifier.activityIntent(this, NOTIFICATION_ID, Intent(this, CameraActivity::class.java)))
            .addAction(Notification.Action.Builder(null, getString(R.string.action_stop), stop).build())
            .build()
    }

    override fun onDestroy() {
        provider?.unbindAll()
        encoder?.stop()
        request?.let { Elo.plugins.get<CameraPlugin>().sendStopped(it.deviceId) }
        activeDevice = null
        current = null
        _streaming.value = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Elo/Camera"
        private const val NOTIFICATION_ID = 10
        private const val ACTION_STOP = "br.com.capivapp.connect.CAMERA_STOP"

        @Volatile var activeDevice: String? = null
            private set
        @Volatile private var current: CameraRequest? = null

        private val _streaming = MutableStateFlow(false)
        val streaming: StateFlow<Boolean> = _streaming.asStateFlow()

        /** Precisa ser chamado com o app à vista (exigência do Android para câmera). */
        fun start(context: Context, request: CameraRequest) {
            current = request
            ContextCompat.startForegroundService(context, Intent(context, CameraStreamService::class.java))
        }

        fun stop(context: Context) {
            if (activeDevice == null) return
            context.startService(Intent(context, CameraStreamService::class.java).setAction(ACTION_STOP))
        }
    }
}
