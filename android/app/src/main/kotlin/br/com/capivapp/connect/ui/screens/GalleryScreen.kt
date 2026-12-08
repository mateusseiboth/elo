package br.com.capivapp.connect.ui.screens

import android.graphics.Bitmap
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.plugin.gallery.GalleryBrowserPlugin
import br.com.capivapp.connect.plugin.gallery.GalleryItem
import br.com.capivapp.connect.plugin.gallery.RemoteGallery
import br.com.capivapp.connect.ui.EloTopBar
import br.com.capivapp.connect.ui.Navigator
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Grade de miniaturas da galeria do PC, por data, com abertura animada e baixar. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun GalleryScreen(nav: Navigator, deviceId: String) {
    val plugin = Elo.plugins.get<GalleryBrowserPlugin>()
    val states by plugin.galleries.state.collectAsStateWithLifecycle()
    val version by plugin.thumbnailVersion.collectAsStateWithLifecycle()
    val gallery = states[deviceId] ?: RemoteGallery()
    var selected by remember { mutableStateOf<GalleryItem?>(null) }
    val grid = rememberLazyGridState()
    LaunchedEffect(deviceId) { plugin.open(deviceId, null) }
    BackHandler(enabled = selected != null) { selected = null }
    val thumbnail: (String) -> Bitmap? = { id -> plugin.thumbnail(deviceId, id).takeIf { version >= 0 } }
    Scaffold(topBar = { EloTopBar(stringResource(R.string.card_gallery), onBack = nav::back) }) { padding ->
        SharedTransitionLayout(Modifier.fillMaxSize().padding(padding)) {
            AnimatedContent(selected, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "gallery") { item ->
                when (item) {
                    null -> GalleryGrid(gallery, grid, thumbnail, this, onSelect = { selected = it }, onAlbum = { plugin.open(deviceId, it) }, onLoadMore = { plugin.loadMore(deviceId) })
                    else -> PhotoViewer(item, thumbnail(item.id), this) {
                        plugin.download(deviceId, item.id)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SharedTransitionScope.GalleryGrid(
    gallery: RemoteGallery,
    grid: LazyGridState,
    thumbnail: (String) -> Bitmap?,
    scope: AnimatedVisibilityScope,
    onSelect: (GalleryItem) -> Unit,
    onAlbum: (String?) -> Unit,
    onLoadMore: () -> Unit,
) {
    val nearEnd by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= grid.layoutInfo.totalItemsCount - 12 } ?: false } }
    LaunchedEffect(nearEnd) { if (nearEnd) onLoadMore() }
    val groups = remember(gallery.items) { gallery.items.groupBy { dayOf(it.takenAt) } }
    Column(Modifier.fillMaxSize()) {
        AlbumChips(gallery, onAlbum)
        if (gallery.isLoading && gallery.items.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        if (gallery.items.isEmpty() && !gallery.isLoading && !gallery.hasMore) {
            Text(stringResource(R.string.gallery_empty), Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge)
        }
        LazyVerticalGrid(
            GridCells.Adaptive(108.dp),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            groups.forEach { (day, items) ->
                item(key = "day-$day", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        DateUtils.formatDateTime(null, day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp),
                    )
                }
                items(items, key = { it.id }) { item ->
                    Thumbnail(item, thumbnail(item.id), scope) { onSelect(item) }
                }
            }
        }
    }
}

private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()

@Composable
private fun AlbumChips(gallery: RemoteGallery, onAlbum: (String?) -> Unit) {
    if (gallery.albums.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = gallery.album == null, onClick = { onAlbum(null) }, label = { Text(stringResource(R.string.gallery_all)) })
        gallery.albums.forEach { album ->
            FilterChip(selected = gallery.album == album.id, onClick = { onAlbum(album.id) }, label = { Text("${album.name} · ${album.count}") })
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SharedTransitionScope.Thumbnail(item: GalleryItem, bitmap: Bitmap?, scope: AnimatedVisibilityScope, onClick: () -> Unit) {
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        when (bitmap) {
            null -> Icon(Icons.Rounded.Image, contentDescription = item.filename, tint = MaterialTheme.colorScheme.outline)
            else -> Image(
                bitmap.asImageBitmap(),
                contentDescription = item.filename,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().sharedElement(rememberSharedContentState("photo-${item.id}"), scope),
            )
        }
        if (item.isVideo) Icon(Icons.Rounded.PlayCircle, contentDescription = null, tint = MaterialTheme.colorScheme.surface, modifier = Modifier.size(32.dp))
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SharedTransitionScope.PhotoViewer(item: GalleryItem, bitmap: Bitmap?, scope: AnimatedVisibilityScope, onDownload: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (bitmap != null) {
                Image(
                    bitmap.asImageBitmap(),
                    contentDescription = item.filename,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().clip(MaterialTheme.shapes.large).sharedElement(rememberSharedContentState("photo-${item.id}"), scope),
                )
            }
        }
        Text(item.filename, style = MaterialTheme.typography.titleMedium)
        Text(
            listOfNotNull(
                DateUtils.formatDateTime(context, item.takenAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME),
                Formatter.formatShortFileSize(context, item.size),
                item.width.takeIf { it > 0 }?.let { "$it × ${item.height}" },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = {
            onDownload()
            Toast.makeText(context, R.string.gallery_downloading, Toast.LENGTH_SHORT).show()
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.Download, contentDescription = null)
            Text(stringResource(R.string.action_download), Modifier.padding(start = 8.dp))
        }
    }
}
