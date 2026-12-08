package br.com.capivapp.connect.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.palette.graphics.Palette
import br.com.capivapp.connect.R
import br.com.capivapp.connect.plugin.mpris.RemotePlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Cores tiradas da capa do álbum. */
data class ArtColors(val container: Color, val content: Color, val accent: Color)

/** Extrai as cores da capa (fora da thread principal); sem capa, usa o tema. */
@Composable
fun rememberArtColors(art: Bitmap?): ArtColors {
    val fallback = ArtColors(
        MaterialTheme.colorScheme.secondaryContainer,
        MaterialTheme.colorScheme.onSecondaryContainer,
        MaterialTheme.colorScheme.primary,
    )
    val extracted by produceState<ArtColors?>(null, art) {
        value = art?.let { bitmap -> withContext(Dispatchers.Default) { paletteColors(bitmap) } }
    }
    val target = extracted ?: fallback
    val container by animateColorAsState(target.container, tween(600), label = "container")
    val content by animateColorAsState(target.content, tween(600), label = "content")
    val accent by animateColorAsState(target.accent, tween(600), label = "accent")
    return ArtColors(container, content, accent)
}

private fun paletteColors(bitmap: Bitmap): ArtColors? {
    val palette = Palette.from(bitmap).maximumColorCount(16).generate()
    val base = palette.darkMutedSwatch ?: palette.mutedSwatch ?: palette.dominantSwatch ?: return null
    val accent = palette.lightVibrantSwatch ?: palette.vibrantSwatch ?: palette.lightMutedSwatch
    return ArtColors(Color(base.rgb), Color(base.bodyTextColor).copy(alpha = 1f), Color(accent?.rgb ?: base.titleTextColor))
}

/** Painel de mídia: capa grande, título, controles grandes e progresso; fundo com a cor da capa. */
@Composable
fun MediaPanel(
    player: RemotePlayer,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val colors = rememberArtColors(player.albumArt)
    Card(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.container, contentColor = colors.content),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (compact) CompactHeader(player) else LargeHeader(player)
            Progress(player, colors)
            Controls(player, colors, onAction)
        }
    }
}

@Composable
private fun LargeHeader(player: RemotePlayer) {
    AlbumArt(player.albumArt, Modifier.fillMaxWidth().aspectRatio(1f))
    Titles(player)
}

@Composable
private fun CompactHeader(player: RemotePlayer) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        AlbumArt(player.albumArt, Modifier.size(96.dp))
        Column(Modifier.weight(1f)) { Titles(player) }
    }
}

@Composable
private fun Titles(player: RemotePlayer) {
    AnimatedContent(player.title to player.artist, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "titles") { (title, artist) ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title.ifEmpty { stringResource(R.string.media_nothing_playing) },
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (artist.isNotEmpty()) Text(artist, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun AlbumArt(art: Bitmap?, modifier: Modifier) {
    Box(modifier.clip(MaterialTheme.shapes.large).background(Color.Black.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
        AnimatedContent(art, transitionSpec = { fadeIn(tween(400)) togetherWith fadeOut(tween(400)) }, label = "art") { bitmap ->
            when (bitmap) {
                null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(48.dp))
                }
                else -> Image(bitmap.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun Progress(player: RemotePlayer, colors: ArtColors) {
    if (player.length <= 0) return
    var position by remember { mutableLongStateOf(player.currentPosition()) }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition()
            delay(500)
        }
    }
    LinearProgressIndicator(
        progress = { (position.toFloat() / player.length).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(),
        color = colors.accent,
        trackColor = colors.content.copy(alpha = 0.2f),
        strokeCap = StrokeCap.Round,
    )
}

@Composable
private fun Controls(player: RemotePlayer, colors: ArtColors, onAction: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onAction("Previous") }, enabled = player.canGoPrevious, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Rounded.SkipPrevious, stringResource(R.string.media_previous), Modifier.size(36.dp))
        }
        FilledIconButton(
            onClick = { onAction("PlayPause") },
            modifier = Modifier.size(76.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.accent, contentColor = colors.container),
        ) {
            AnimatedContent(player.isPlaying, label = "play") { playing ->
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, stringResource(R.string.media_play_pause), Modifier.size(44.dp))
            }
        }
        IconButton(onClick = { onAction("Next") }, enabled = player.canGoNext, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Rounded.SkipNext, stringResource(R.string.media_next), Modifier.size(36.dp))
        }
    }
}
