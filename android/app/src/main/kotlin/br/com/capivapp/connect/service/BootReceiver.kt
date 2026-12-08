package br.com.capivapp.connect.service

import br.com.capivapp.connect.core.runQuietly
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Sobe o serviço quando o celular liga ou o app é atualizado. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val accepted = intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!accepted) return
        runQuietly { EloService.start(context) }
    }
}
