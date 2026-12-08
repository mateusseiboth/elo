package app.elo.android.plugin.clipboard

import android.app.Activity
import android.widget.Toast
import app.elo.android.Elo
import app.elo.android.R

/**
 * Tela transparente: o Android só entrega a área de transferência a quem tem foco, então
 * esperamos a janela ganhar foco, lemos, enviamos e fechamos.
 */
class ClipboardSendActivity : Activity() {
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val sent = Elo.plugins.get<ClipboardPlugin>().readAndSend(force = true)
        val message = if (sent) R.string.clipboard_sent else R.string.clipboard_empty
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
