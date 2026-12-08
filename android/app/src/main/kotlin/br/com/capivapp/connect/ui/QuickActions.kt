package br.com.capivapp.connect.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.DeviceSnapshot
import br.com.capivapp.connect.plugin.clipboard.ClipboardPlugin
import br.com.capivapp.connect.plugin.findmyphone.FindMyPhonePlugin
import br.com.capivapp.connect.plugin.share.SharePlugin
import br.com.capivapp.connect.protocol.PacketTypes

/** Uma ação rápida: botão redondo com legenda. */
private class QuickAction(
    val plugin: String,
    val type: String,
    val icon: ImageVector,
    val label: Int,
    val run: (QuickActionScope) -> Unit,
)

/** O que uma ação rápida pode fazer: abrir o seletor de arquivos, navegar, avisar. */
class QuickActionScope(
    val device: DeviceSnapshot,
    val pickFiles: () -> Unit,
    val openTouchpad: () -> Unit,
    val toast: (Int) -> Unit,
)

private val actions = listOf(
    QuickAction("share", PacketTypes.SHARE_REQUEST, Icons.Rounded.UploadFile, R.string.action_send_files) { it.pickFiles() },
    QuickAction("clipboard", PacketTypes.CLIPBOARD, Icons.Rounded.ContentPaste, R.string.quick_clipboard) { scope ->
        val sent = Elo.plugins.get<ClipboardPlugin>().readAndSend(force = true)
        scope.toast(if (sent) R.string.clipboard_sent else R.string.clipboard_empty)
    },
    QuickAction("findmyphone", PacketTypes.FIND_MY_PHONE, Icons.Rounded.NotificationsActive, R.string.quick_ring) { scope ->
        Elo.plugins.get<FindMyPhonePlugin>().ringRemote(scope.device.id)
        scope.toast(R.string.ring_sent)
    },
    QuickAction("mousepad", PacketTypes.MOUSEPAD_REQUEST, Icons.Rounded.Mouse, R.string.card_touchpad) { it.openTouchpad() },
)

/** Botões redondos de ação rápida (enviar arquivo, área de transferência, tocar, touchpad). */
@Composable
fun QuickActions(
    device: DeviceSnapshot,
    onOpenTouchpad: () -> Unit,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surface,
    content: Color = MaterialTheme.colorScheme.primary,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val enabled by Elo.plugins.enabled.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        Elo.plugins.get<SharePlugin>().sendFiles(device.id, uris)
        Toast.makeText(context, R.string.share_started, Toast.LENGTH_SHORT).show()
    }
    val scope = QuickActionScope(
        device = device,
        pickFiles = { picker.launch(arrayOf("*/*")) },
        openTouchpad = onOpenTouchpad,
        toast = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() },
    )
    val visible = actions.filter { it.plugin in enabled && device.canReceive(it.type) }
    if (visible.isEmpty()) return
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        visible.forEach { action ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalIconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        action.run(scope)
                    },
                    modifier = Modifier.size(56.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = container, contentColor = content),
                ) { Icon(action.icon, contentDescription = null) }
                Text(stringResource(action.label), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
            }
        }
    }
}
