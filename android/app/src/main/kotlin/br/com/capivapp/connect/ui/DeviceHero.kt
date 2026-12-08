package br.com.capivapp.connect.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Battery2Bar
import androidx.compose.material.icons.rounded.Battery5Bar
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.DeviceSnapshot
import br.com.capivapp.connect.plugin.battery.BatteryPlugin
import br.com.capivapp.connect.plugin.battery.BatteryStatus
import br.com.capivapp.connect.plugin.mpris.MprisRemotePlugin

private val ConnectedGreen = Color(0xFF2E9D5B)

/** Cartão grande do aparelho pareado: ícone, nome, estado, bateria, mídia e ações rápidas. */
@Composable
fun DeviceHero(device: DeviceSnapshot, onOpen: () -> Unit, onOpenTouchpad: () -> Unit, modifier: Modifier = Modifier) {
    val batteries by Elo.plugins.get<BatteryPlugin>().remote.state.collectAsStateWithLifecycle()
    val battery = batteries[device.id]?.takeIf { it.hasBattery }
    Card(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth().animateContentSize(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                IconBadge(
                    device.type.icon(),
                    size = 64.dp,
                    container = MaterialTheme.colorScheme.primary,
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(device.name, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    StatusRow(device, battery)
                }
            }
            AnimatedVisibility(device.isReachable, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    NowPlayingStrip(device)
                    QuickActions(device, onOpenTouchpad)
                }
            }
        }
    }
}

@Composable
private fun StatusRow(device: DeviceSnapshot, battery: BatteryStatus?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusPill(device.isReachable)
        battery?.let { BatteryLabel(it) }
    }
}

@Composable
fun StatusPill(connected: Boolean) {
    val color = if (connected) ConnectedGreen else MaterialTheme.colorScheme.outline
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(
            stringResource(if (connected) R.string.status_connected else R.string.status_out_of_reach),
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
fun BatteryLabel(battery: BatteryStatus) {
    val icon = when {
        battery.isCharging -> Icons.Rounded.BatteryChargingFull
        battery.charge >= 80 -> Icons.Rounded.BatteryFull
        battery.charge >= 35 -> Icons.Rounded.Battery5Bar
        else -> Icons.Rounded.Battery2Bar
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.battery_level, battery.charge), style = MaterialTheme.typography.labelLarge)
    }
}

/** Faixa do que está tocando no PC, com tocar e pausar. */
@Composable
private fun NowPlayingStrip(device: DeviceSnapshot) {
    val plugin = Elo.plugins.get<MprisRemotePlugin>()
    val states by plugin.media.state.collectAsStateWithLifecycle()
    val player = states[device.id]?.active?.takeIf { it.title.isNotEmpty() } ?: return
    val colors = rememberArtColors(player.albumArt)
    Surface(shape = MaterialTheme.shapes.large, color = colors.container, contentColor = colors.content) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AlbumArt(player.albumArt, Modifier.size(48.dp))
            Column(Modifier.weight(1f)) {
                Text(player.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (player.artist.isNotEmpty()) Text(player.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { plugin.sendAction(device.id, player.name, "PlayPause") }) {
                Icon(if (player.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, stringResource(R.string.media_play_pause))
            }
        }
    }
}
