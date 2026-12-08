package br.com.capivapp.connect.device

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.core.Notifier
import br.com.capivapp.connect.ui.MainActivity

/** Notificação do pedido de pareamento, com o código e os botões aceitar e recusar. */
class PairingNotifier(private val context: Context) {
    fun showRequest(device: Device, code: String?) {
        val requestCode = device.id.hashCode()
        val open = Notifier.activityIntent(context, requestCode, MainActivity.openDevice(context, device.id))
        val accept = Notifier.broadcastIntent(context, requestCode + 1, PairingActionReceiver.intent(context, device.id, true))
        val reject = Notifier.broadcastIntent(context, requestCode + 2, PairingActionReceiver.intent(context, device.id, false))
        val text = code?.let { context.getString(R.string.pair_request_code, it) } ?: context.getString(R.string.pair_request_text)
        val notification = Notification.Builder(context, NotificationChannels.PAIRING)
            .setSmallIcon(R.drawable.ic_elo)
            .setContentTitle(context.getString(R.string.pair_request_title, device.name))
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(TIMEOUT_MS)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.action_accept), accept).build())
            .addAction(Notification.Action.Builder(null, context.getString(R.string.action_reject), reject).build())
            .build()
        Notifier.show(context, TAG, requestCode, notification)
    }

    fun cancel(deviceId: String) = Notifier.cancel(context, TAG, deviceId.hashCode())

    private companion object {
        const val TAG = "pairing"
        const val TIMEOUT_MS = 30_000L
    }
}

class PairingActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val deviceId = intent.getStringExtra(EXTRA_DEVICE) ?: return
        if (intent.getBooleanExtra(EXTRA_ACCEPT, false)) Elo.registry.acceptPairing(deviceId) else Elo.registry.rejectPairing(deviceId)
    }

    companion object {
        private const val EXTRA_DEVICE = "device"
        private const val EXTRA_ACCEPT = "accept"

        fun intent(context: Context, deviceId: String, accept: Boolean): Intent =
            Intent(context, PairingActionReceiver::class.java)
                .putExtra(EXTRA_DEVICE, deviceId)
                .putExtra(EXTRA_ACCEPT, accept)
    }
}
