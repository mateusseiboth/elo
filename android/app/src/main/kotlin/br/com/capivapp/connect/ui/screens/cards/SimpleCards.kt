package br.com.capivapp.connect.ui.screens.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.DeviceSnapshot
import br.com.capivapp.connect.plugin.mpris.MprisRemotePlugin
import br.com.capivapp.connect.ui.FeatureCard
import br.com.capivapp.connect.ui.MediaPanel
import br.com.capivapp.connect.ui.Navigator
import br.com.capivapp.connect.ui.Route

@Composable
fun MediaCard(nav: Navigator, device: DeviceSnapshot) {
    val plugin = Elo.plugins.get<MprisRemotePlugin>()
    val states by plugin.media.state.collectAsStateWithLifecycle()
    val player = states[device.id]?.active?.takeIf { it.title.isNotEmpty() }
    if (player == null) {
        FeatureCard(Icons.Rounded.MusicNote, stringResource(R.string.card_media)) {
            Text(stringResource(R.string.media_nothing_playing))
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MediaPanel(player, onAction = { plugin.sendAction(device.id, player.name, it) }, compact = true)
        FilledTonalButton(onClick = { nav.open(Route.Media(device.id)) }) { Text(stringResource(R.string.action_open_controls)) }
    }
}

@Composable
fun GalleryCard(nav: Navigator, device: DeviceSnapshot) {
    FeatureCard(Icons.Rounded.PhotoLibrary, stringResource(R.string.card_gallery)) {
        Text(stringResource(R.string.gallery_card_text))
        FilledTonalButton(onClick = { nav.open(Route.Gallery(device.id)) }) { Text(stringResource(R.string.action_open_gallery)) }
    }
}

@Composable
fun CommandsCard(nav: Navigator, device: DeviceSnapshot) {
    FeatureCard(Icons.Rounded.Terminal, stringResource(R.string.card_commands)) {
        FilledTonalButton(onClick = { nav.open(Route.Commands(device.id)) }) { Text(stringResource(R.string.action_open_commands)) }
    }
}

@Composable
fun VolumeCard(nav: Navigator, device: DeviceSnapshot) {
    FeatureCard(Icons.AutoMirrored.Rounded.VolumeUp, stringResource(R.string.card_volume)) {
        FilledTonalButton(onClick = { nav.open(Route.Volume(device.id)) }) { Text(stringResource(R.string.action_open_volume)) }
    }
}
