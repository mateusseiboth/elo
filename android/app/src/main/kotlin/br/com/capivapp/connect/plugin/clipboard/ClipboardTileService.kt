package br.com.capivapp.connect.plugin.clipboard

import android.content.Context
import br.com.capivapp.connect.core.AppLocale
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService

/** Bloco das Configurações Rápidas: abre uma tela invisível que lê e envia a área de transferência. */
class ClipboardTileService : TileService() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onClick() {
        val intent = Intent(this, ClipboardSendActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            return
        }
        startBeforeUpsideDownCake(intent)
    }

    /** Antes do Android 14 só existe a versão com `Intent`. */
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun startBeforeUpsideDownCake(intent: Intent) {
        startActivityAndCollapse(intent)
    }
}
