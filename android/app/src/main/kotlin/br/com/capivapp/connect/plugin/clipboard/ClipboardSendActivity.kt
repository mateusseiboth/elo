package br.com.capivapp.connect.plugin.clipboard

import android.content.Context
import br.com.capivapp.connect.core.AppLocale
import android.app.Activity
import android.widget.Toast
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R

/**
 * Tela transparente: o Android só entrega a área de transferência a quem tem foco, então
 * esperamos a janela ganhar foco, lemos, enviamos e fechamos.
 */
class ClipboardSendActivity : Activity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val sent = Elo.plugins.get<ClipboardPlugin>().readAndSend(force = true)
        val message = if (sent) R.string.clipboard_sent else R.string.clipboard_empty
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
