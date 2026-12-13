package br.com.capivapp.connect.plugin.camera

import android.content.Context
import br.com.capivapp.connect.core.AppLocale
import android.Manifest
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.ui.EloTheme
import br.com.capivapp.connect.ui.rememberPermissionRequest

/** Tela aberta pelo pedido do PC: libera a câmera e mostra que a transmissão está ativa. */
class CameraActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val plugin = Elo.plugins.get<CameraPlugin>()
        setContent {
            EloTheme {
                val streaming by CameraStreamService.streaming.collectAsStateWithLifecycle()
                val pending by plugin.pending.collectAsStateWithLifecycle()
                var request by remember { mutableStateOf(pending) }
                val permission = rememberPermissionRequest(listOf(Manifest.permission.CAMERA), R.string.permission_camera) {
                    plugin.consumePending()?.let { CameraStreamService.start(this, it) }
                }
                LaunchedEffect(pending) { pending?.let { request = it } }
                CameraContent(
                    streaming = streaming,
                    deviceName = request?.deviceName,
                    onStart = permission.request,
                    onStop = {
                        CameraStreamService.stop(this)
                        finish()
                    },
                    onClose = ::finish,
                )
            }
        }
    }
}

@Composable
private fun CameraContent(streaming: Boolean, deviceName: String?, onStart: () -> Unit, onStop: () -> Unit, onClose: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                if (streaming) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                contentDescription = null,
                modifier = Modifier.size(96.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            val title = when {
                streaming -> stringResource(R.string.camera_streaming_title)
                deviceName != null -> stringResource(R.string.camera_request_title, deviceName)
                else -> stringResource(R.string.camera_no_request)
            }
            Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            when {
                streaming -> Button(onClick = onStop) { Text(stringResource(R.string.action_stop)) }
                deviceName != null -> Button(onClick = onStart) { Text(stringResource(R.string.camera_start)) }
                else -> OutlinedButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
            }
        }
    }
}
