package br.com.capivapp.connect.plugin.clipboard

import android.content.Context
import br.com.capivapp.connect.core.AppLocale
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.IntentCompat
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.service.EloService

/**
 * "Copiar no computador" no menu de compartilhar: a foto ou o texto vai direto para a área de
 * transferência do PC. Lê enquanto a permissão do compartilhamento vale e fecha.
 */
class ClipboardCopyActivity : Activity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EloService.start(this)
        val plugin = Elo.plugins.get<ClipboardPlugin>()
        val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        val copied = when {
            uri != null -> plugin.sendUri(uri)
            !text.isNullOrBlank() -> plugin.sendText(text)
            else -> false
        }
        val message = when (copied) {
            true -> R.string.clipboard_copied_pc
            false -> R.string.clipboard_copy_failed
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
