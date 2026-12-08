package br.com.capivapp.connect.ui.screens

import android.Manifest
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.DeviceSnapshot
import br.com.capivapp.connect.device.PairingUi
import br.com.capivapp.connect.service.EloService
import br.com.capivapp.connect.ui.DeviceHero
import br.com.capivapp.connect.ui.IconBadge
import br.com.capivapp.connect.ui.Navigator
import br.com.capivapp.connect.ui.Route
import br.com.capivapp.connect.ui.SectionTitle
import br.com.capivapp.connect.ui.icon
import br.com.capivapp.connect.ui.rememberPermissionRequest

/** Tela inicial: pareados em destaque, aparelhos por perto numa lista abaixo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesScreen(nav: Navigator) {
    val devices by Elo.registry.snapshots.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    LaunchedEffect(Unit) { Elo.registry.messages.collect { snackbar.showSnackbar(it) } }
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = { EloService.refresh(context) }) { Icon(Icons.Rounded.Refresh, stringResource(R.string.action_refresh)) }
                    IconButton(onClick = { nav.open(Route.Settings) }) { Icon(Icons.Rounded.Settings, stringResource(R.string.settings_title)) }
                },
                scrollBehavior = scroll,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val paired = devices.filter { it.isPaired }
        val nearby = devices.filter { !it.isPaired }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item { NotificationPermissionBanner() }
            items(paired, key = { it.id }) { device ->
                DeviceHero(
                    device,
                    onOpen = { nav.open(Route.Device(device.id)) },
                    onOpenTouchpad = { nav.open(Route.Touchpad(device.id)) },
                    modifier = Modifier.animateItem(),
                )
            }
            if (nearby.isNotEmpty()) item { SectionTitle(stringResource(R.string.devices_nearby), Modifier.padding(top = 8.dp)) }
            items(nearby, key = { it.id }) { device ->
                NearbyRow(device, Modifier.animateItem()) { nav.open(Route.Device(device.id)) }
            }
            if (devices.isEmpty()) item { EmptyState { EloService.refresh(context) } }
        }
    }
    IncomingPairingDialog(devices)
    OutgoingPairingDialog(devices)
}

@Composable
private fun NearbyRow(device: DeviceSnapshot, modifier: Modifier, onOpen: () -> Unit) {
    Card(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            leadingContent = { IconBadge(device.type.icon()) },
            headlineContent = { Text(device.name, style = MaterialTheme.typography.titleMedium) },
            supportingContent = { Text(stringResource(statusOf(device))) },
            trailingContent = {
                FilledTonalButton(onClick = { Elo.registry.requestPairing(device.id) }, enabled = device.pairing == PairingUi.None) {
                    Text(stringResource(R.string.action_pair))
                }
            },
        )
    }
}

private fun statusOf(device: DeviceSnapshot): Int = when (device.pairing) {
    is PairingUi.RequestedByPeer -> R.string.status_wants_to_pair
    is PairingUi.Requested -> R.string.status_pairing
    PairingUi.None -> R.string.status_available
}

/** Nada por perto: um radar pulsando e o que fazer. */
@Composable
private fun EmptyState(onRetry: () -> Unit) {
    val pulse = rememberInfiniteTransition(label = "radar")
    val alpha by pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(1200), RepeatMode.Reverse), label = "alpha")
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.alpha(alpha)) {
            IconBadge(
                Icons.Rounded.WifiFind,
                size = 120.dp,
                container = MaterialTheme.colorScheme.primaryContainer,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Text(stringResource(R.string.devices_empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.devices_empty_text),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.action_search_again)) }
    }
}

/** Sem notificações o aviso de pareamento não aparece: pedimos logo na entrada. */
@Composable
private fun NotificationPermissionBanner() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val permission = rememberPermissionRequest(listOf(Manifest.permission.POST_NOTIFICATIONS), R.string.permission_notifications)
    AnimatedVisibility(!permission.granted) {
        Card(
            Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.Notifications, contentDescription = null, modifier = Modifier.size(28.dp))
                Text(stringResource(R.string.banner_notifications), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Button(onClick = permission.request) { Text(stringResource(R.string.action_allow)) }
            }
        }
    }
}
