package br.com.capivapp.connect.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.plugin.mpris.MprisRemotePlugin
import br.com.capivapp.connect.plugin.mpris.RemotePlayer
import br.com.capivapp.connect.ui.EloTopBar
import br.com.capivapp.connect.ui.MediaPanel
import br.com.capivapp.connect.ui.Navigator
import kotlinx.coroutines.delay

/** Controle dos players do PC. */
@Composable
fun MediaScreen(nav: Navigator, deviceId: String) {
    val plugin = Elo.plugins.get<MprisRemotePlugin>()
    val states by plugin.media.state.collectAsStateWithLifecycle()
    val media = states[deviceId]
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val player = media?.players?.get(selected) ?: media?.active
    Scaffold(topBar = { EloTopBar(stringResource(R.string.card_media), onBack = nav::back) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val names = media?.players?.keys.orEmpty()
            if (names.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    names.forEach { name -> FilterChip(selected = name == player?.name, onClick = { selected = name }, label = { Text(name) }) }
                }
            }
            if (player == null) {
                Text(stringResource(R.string.media_no_players))
                return@Column
            }
            PlayerView(player, deviceId, plugin)
        }
    }
}

@Composable
private fun PlayerView(player: RemotePlayer, deviceId: String, plugin: MprisRemotePlugin) {
    MediaPanel(player, onAction = { plugin.sendAction(deviceId, player.name, it) })
    if (player.canSeek && player.length > 0) SeekBar(player) { plugin.seekTo(deviceId, player.name, it) }
    VolumeBar(player.volume) { plugin.setVolume(deviceId, player.name, it) }
}

/** A posição anda sozinha enquanto toca; arrastar só envia ao soltar. */
@Composable
private fun SeekBar(player: RemotePlayer, onSeek: (Long) -> Unit) {
    var position by remember { mutableLongStateOf(player.currentPosition()) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition()
            delay(500)
        }
    }
    Column {
        Slider(
            value = dragging ?: (position.toFloat() / player.length).coerceIn(0f, 1f),
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { onSeek((it * player.length).toLong()) }
                dragging = null
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatTime(position), style = MaterialTheme.typography.labelMedium)
            Text(formatTime(player.length), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun VolumeBar(volume: Int, onChange: (Int) -> Unit) {
    var value by remember(volume) { mutableStateOf(volume.toFloat()) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = stringResource(R.string.media_volume))
        Slider(value = value, onValueChange = { value = it }, onValueChangeFinished = { onChange(value.toInt()) }, valueRange = 0f..100f)
    }
}

private fun formatTime(ms: Long): String {
    val seconds = ms / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}
