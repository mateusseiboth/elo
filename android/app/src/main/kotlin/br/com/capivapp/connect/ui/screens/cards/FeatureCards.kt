package br.com.capivapp.connect.ui.screens.cards

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.device.DeviceSnapshot
import br.com.capivapp.connect.ui.Navigator
import br.com.capivapp.connect.protocol.PacketTypes

/** Um cartão por função; só aparece se a função está ligada e o outro lado a suporta. */
private class CardSpec(
    val plugin: String,
    val isSupported: (DeviceSnapshot) -> Boolean,
    val content: @Composable (Navigator, DeviceSnapshot) -> Unit,
)

private val cards = listOf(
    CardSpec("mpris_remote", { it.canSend(PacketTypes.MPRIS) }) { nav, device -> MediaCard(nav, device) },
    CardSpec("gallery_browser", { it.canReceive(PacketTypes.ELO_GALLERY_REQUEST) }) { nav, device -> GalleryCard(nav, device) },
    CardSpec("runcommand", { it.canSend(PacketTypes.RUN_COMMAND) }) { nav, device -> CommandsCard(nav, device) },
    CardSpec("systemvolume", { it.canSend(PacketTypes.SYSTEM_VOLUME) }) { nav, device -> VolumeCard(nav, device) },
)

@Composable
fun FeatureCards(nav: Navigator, device: DeviceSnapshot) {
    val enabled by Elo.plugins.enabled.collectAsStateWithLifecycle()
    cards.forEach { spec ->
        AnimatedVisibility(spec.plugin in enabled && spec.isSupported(device), enter = fadeIn() + expandVertically()) {
            spec.content(nav, device)
        }
    }
    PermissionsCard(device, enabled)
}
