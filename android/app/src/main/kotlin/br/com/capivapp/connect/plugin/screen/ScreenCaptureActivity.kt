package br.com.capivapp.connect.plugin.screen

import android.content.Context
import br.com.capivapp.connect.core.AppLocale
import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R

/** Tela invisível que pede ao Android o consentimento para capturar a tela. */
class ScreenCaptureActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = Elo.plugins.get<ScreenPlugin>().consumePending()
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null && request != null) {
            ScreenStreamService.start(this, request, result.resultCode, data)
            if (!EloAccessibilityService.isEnabled(this)) Toast.makeText(this, R.string.screen_input_hint, Toast.LENGTH_LONG).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        if (Elo.plugins.get<ScreenPlugin>().pending == null) {
            finish()
            return
        }
        consent.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }
}
