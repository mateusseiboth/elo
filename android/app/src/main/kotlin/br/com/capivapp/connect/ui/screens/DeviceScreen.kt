package br.com.capivapp.connect.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.DeviceSnapshot
import br.com.capivapp.connect.device.PairingUi
import br.com.capivapp.connect.plugin.ping.PingPlugin
import br.com.capivapp.connect.ui.EloTopBar
import br.com.capivapp.connect.ui.FeatureCard
import br.com.capivapp.connect.ui.Navigator
import br.com.capivapp.connect.ui.icon
import br.com.capivapp.connect.ui.BatteryLabel
import br.com.capivapp.connect.ui.IconBadge
import br.com.capivapp.connect.ui.QuickActions
import br.com.capivapp.connect.ui.Route
import br.com.capivapp.connect.ui.StatusPill
import br.com.capivapp.connect.plugin.battery.BatteryPlugin
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import br.com.capivapp.connect.ui.screens.cards.FeatureCards

@Composable
fun DeviceScreen(nav: Navigator, deviceId: String) {
    val devices by Elo.registry.snapshots.collectAsStateWithLifecycle()
    val device = devices.firstOrNull { it.id == deviceId }
    Scaffold(
        topBar = {
            EloTopBar(device?.name ?: stringResource(R.string.app_name), onBack = nav::back) {
                device?.takeIf { it.isPaired }?.let { DeviceMenu(it, onUnpaired = nav::back) }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                device == null -> Text(stringResource(R.string.device_gone))
                !device.isPaired -> PairingCard(device)
                !device.isReachable -> Text(stringResource(R.string.device_out_of_reach))
                else -> {
                    DeviceHeader(device, nav)
                    FeatureCards(nav, device)
                }
            }
        }
    }
    IncomingPairingDialog(devices)
    OutgoingPairingDialog(devices)
}

/** Cabeçalho do aparelho conectado: ícone grande, estado, bateria e ações rápidas. */
@Composable
private fun DeviceHeader(device: DeviceSnapshot, nav: Navigator) {
    val batteries by Elo.plugins.get<BatteryPlugin>().remote.state.collectAsStateWithLifecycle()
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconBadge(device.type.icon(), size = 96.dp, container = MaterialTheme.colorScheme.primaryContainer, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            StatusPill(device.isReachable)
            batteries[device.id]?.takeIf { it.hasBattery }?.let { BatteryLabel(it) }
        }
        QuickActions(
            device,
            onOpenTouchpad = { nav.open(Route.Touchpad(device.id)) },
            container = MaterialTheme.colorScheme.secondaryContainer,
            content = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun DeviceMenu(device: DeviceSnapshot, onUnpaired: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.action_more)) }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_ping)) },
            enabled = device.isReachable,
            onClick = {
                open = false
                Elo.plugins.get<PingPlugin>().sendPing(device.id)
            },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_unpair)) },
            onClick = {
                open = false
                Elo.registry.unpair(device.id)
                onUnpaired()
            },
        )
    }
}

@Composable
private fun PairingCard(device: DeviceSnapshot) {
    FeatureCard(device.type.icon(), stringResource(R.string.pair_card_title)) {
        when (val pairing = device.pairing) {
            is PairingUi.Requested -> {
                PairingCode(pairing.code, R.string.pair_waiting)
                OutlinedButton(onClick = { Elo.registry.rejectPairing(device.id) }) { Text(stringResource(R.string.action_cancel)) }
            }
            is PairingUi.RequestedByPeer -> PairingCode(pairing.code, R.string.pair_dialog_text)
            PairingUi.None -> {
                Text(stringResource(R.string.pair_card_text))
                Button(onClick = { Elo.registry.requestPairing(device.id) }, enabled = device.isReachable) {
                    Text(stringResource(R.string.action_pair))
                }
            }
        }
    }
}
