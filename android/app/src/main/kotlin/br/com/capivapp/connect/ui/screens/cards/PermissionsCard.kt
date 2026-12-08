package br.com.capivapp.connect.ui.screens.cards

import android.Manifest
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.DeviceSnapshot
import br.com.capivapp.connect.plugin.notifications.EloNotificationListener
import br.com.capivapp.connect.plugin.screen.EloAccessibilityService
import br.com.capivapp.connect.ui.FeatureCard
import br.com.capivapp.connect.ui.NOTIFICATION_LISTENER_SETTINGS
import br.com.capivapp.connect.ui.PermissionState
import br.com.capivapp.connect.ui.rememberPermissionRequest
import br.com.capivapp.connect.ui.rememberSettingsAccess
import br.com.capivapp.connect.protocol.PacketTypes

/** O que o PC usa deste celular e ainda falta permitir. */
private class Gate(val plugin: String, val label: Int, val isWanted: (DeviceSnapshot) -> Boolean, val state: @Composable () -> PermissionState)

private val mediaPermissions = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private val gates = listOf(
    Gate("notifications", R.string.gate_notifications, { it.canReceive(PacketTypes.NOTIFICATION) }) {
        rememberSettingsAccess(EloNotificationListener::isEnabled, NOTIFICATION_LISTENER_SETTINGS, R.string.permission_notification_access)
    },
    Gate("mpris_receiver", R.string.gate_media, { it.canSend(PacketTypes.MPRIS_REQUEST) }) {
        rememberSettingsAccess(EloNotificationListener::isEnabled, NOTIFICATION_LISTENER_SETTINGS, R.string.permission_media_access)
    },
    Gate("sms", R.string.gate_sms, { it.canSend(PacketTypes.SMS_REQUEST_CONVERSATIONS) }) {
        rememberPermissionRequest(
            listOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS),
            R.string.permission_sms,
        )
    },
    Gate("telephony", R.string.gate_calls, { it.canReceive(PacketTypes.TELEPHONY) }) {
        rememberPermissionRequest(
            listOf(
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.ANSWER_PHONE_CALLS,
            ),
            R.string.permission_calls,
        )
    },
    Gate("gallery_server", R.string.gate_gallery, { it.canSend(PacketTypes.ELO_GALLERY_REQUEST) }) {
        rememberPermissionRequest(mediaPermissions, R.string.permission_gallery)
    },
    Gate("screen", R.string.gate_screen_control, { it.canSend(PacketTypes.ELO_SCREEN_REQUEST) }) {
        // Divulgação em destaque exigida pela Play para serviço de acessibilidade que não é ferramenta de
        // acessibilidade: diz o que o serviço acessa, para quê, e pede aceite explícito.
        rememberSettingsAccess(
            EloAccessibilityService::isEnabled,
            Settings.ACTION_ACCESSIBILITY_SETTINGS,
            R.string.permission_screen_control,
            title = R.string.gate_screen_control,
            confirm = R.string.action_accept,
        )
    },
    Gate("connectivity_report", R.string.gate_signal, { it.canReceive(PacketTypes.CONNECTIVITY_REPORT) }) {
        rememberPermissionRequest(listOf(Manifest.permission.READ_PHONE_STATE), R.string.permission_signal)
    },
)

@Composable
fun PermissionsCard(device: DeviceSnapshot, enabled: Set<String>) {
    val wanted = gates.filter { it.plugin in enabled && it.isWanted(device) }
    val pending = wanted.map { it to it.state() }.filter { !it.second.granted }
    if (pending.isEmpty()) return
    FeatureCard(Icons.Rounded.Lock, stringResource(R.string.card_permissions)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pending.forEach { (gate, state) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(gate.label), modifier = Modifier.weight(1f))
                    FilledTonalButton(onClick = state.request) { Text(stringResource(R.string.action_allow)) }
                }
            }
        }
    }
}
