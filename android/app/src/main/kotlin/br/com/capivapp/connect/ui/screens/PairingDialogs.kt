package br.com.capivapp.connect.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.DeviceSnapshot
import br.com.capivapp.connect.device.PairingUi
import br.com.capivapp.connect.ui.PairingCodeStyle

/** Pedido de pareamento vindo do outro aparelho, com o código para conferir. */
@Composable
fun IncomingPairingDialog(devices: List<DeviceSnapshot>) {
    val device = devices.firstOrNull { it.pairing is PairingUi.RequestedByPeer } ?: return
    val code = (device.pairing as PairingUi.RequestedByPeer).code
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(Icons.Rounded.Link, contentDescription = null) },
        title = { Text(stringResource(R.string.pair_request_title, device.name), textAlign = TextAlign.Center) },
        text = { PairingCode(code, R.string.pair_dialog_text) },
        confirmButton = { TextButton(onClick = { Elo.registry.acceptPairing(device.id) }) { Text(stringResource(R.string.action_accept)) } },
        dismissButton = { TextButton(onClick = { Elo.registry.rejectPairing(device.id) }) { Text(stringResource(R.string.action_reject)) } },
    )
}

/** Nosso pedido em andamento: mostra o código e espera o outro lado aceitar. */
@Composable
fun OutgoingPairingDialog(devices: List<DeviceSnapshot>) {
    val device = devices.firstOrNull { it.pairing is PairingUi.Requested } ?: return
    val code = (device.pairing as PairingUi.Requested).code
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(Icons.Rounded.Link, contentDescription = null) },
        title = { Text(stringResource(R.string.pair_outgoing_title, device.name), textAlign = TextAlign.Center) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                PairingCode(code, R.string.pair_waiting)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { Elo.registry.rejectPairing(device.id) }) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Código de 8 dígitos em dois blocos, grande e espaçado. */
@Composable
fun PairingCode(code: String?, explanation: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(explanation), textAlign = TextAlign.Center)
        code?.let {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(
                    it.chunked(4).joinToString(" "),
                    style = PairingCodeStyle,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
        }
    }
}
