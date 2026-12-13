package br.com.capivapp.connect.plugin.share

import android.content.Context
import br.com.capivapp.connect.core.AppLocale
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.DeviceSnapshot
import br.com.capivapp.connect.service.EloService
import br.com.capivapp.connect.ui.EloTheme
import br.com.capivapp.connect.ui.icon
import br.com.capivapp.connect.protocol.PacketTypes

/** "Enviar para o PC" no menu de compartilhamento: escolhe o aparelho e envia. */
class ShareActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EloService.start(this)
        val shared = readShared(intent)
        if (shared == null) {
            finish()
            return
        }
        setContent {
            EloTheme {
                val devices by Elo.registry.snapshots.collectAsStateWithLifecycle()
                val targets = devices.filter { it.isPaired && it.isReachable && it.canReceive(PacketTypes.SHARE_REQUEST) }
                DevicePicker(targets, onPick = { send(it, shared) }, onDismiss = ::finish)
            }
        }
    }

    private sealed interface Shared {
        data class Files(val uris: List<Uri>) : Shared

        data class Text(val text: String) : Shared
    }

    private fun readShared(intent: Intent): Shared? {
        val uris = readUris(intent)
        if (uris.isNotEmpty()) return Shared.Files(uris)
        return intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let(Shared::Text)
    }

    @Suppress("DEPRECATION")
    private fun readUris(intent: Intent): List<Uri> {
        val multiple = intent.action == Intent.ACTION_SEND_MULTIPLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (multiple) return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            return listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        }
        if (multiple) return intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        return listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM))
    }

    private fun send(device: DeviceSnapshot, shared: Shared) {
        val plugin = Elo.plugins.get<SharePlugin>()
        when (shared) {
            is Shared.Files -> plugin.sendFiles(device.id, shared.uris)
            is Shared.Text -> plugin.sendText(device.id, shared.text)
        }
        Toast.makeText(this, getString(R.string.share_sending_to, device.name), Toast.LENGTH_SHORT).show()
        finish()
    }
}

@Composable
private fun DevicePicker(targets: List<DeviceSnapshot>, onPick: (DeviceSnapshot) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_pick_device)) },
        text = {
            Column {
                if (targets.isEmpty()) Text(stringResource(R.string.share_no_devices))
                targets.forEach { device ->
                    ListItem(
                        modifier = Modifier.clickable { onPick(device) },
                        leadingContent = { Icon(device.type.icon(), contentDescription = null) },
                        headlineContent = { Text(device.name) },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
