package br.com.capivapp.connect.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.plugin.systemvolume.Sink
import br.com.capivapp.connect.plugin.systemvolume.SystemVolumePlugin
import br.com.capivapp.connect.ui.EloTopBar
import br.com.capivapp.connect.ui.Navigator

@Composable
fun VolumeScreen(nav: Navigator, deviceId: String) {
    val plugin = Elo.plugins.get<SystemVolumePlugin>()
    val states by plugin.sinks.state.collectAsStateWithLifecycle()
    val sinks = states[deviceId].orEmpty()
    Scaffold(topBar = { EloTopBar(stringResource(R.string.card_volume), onBack = nav::back) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (sinks.isEmpty()) item { Text(stringResource(R.string.volume_empty)) }
            items(sinks, key = { it.name }) { sink -> SinkCard(sink, deviceId, plugin) }
        }
    }
}

@Composable
private fun SinkCard(sink: Sink, deviceId: String, plugin: SystemVolumePlugin) {
    var value by remember(sink.volume) { mutableFloatStateOf(sink.volume.toFloat()) }
    Card {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = sink.enabled, onClick = { plugin.setDefault(deviceId, sink.name) })
                Text(sink.description, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { plugin.setMuted(deviceId, sink.name, !sink.muted) }) {
                    Icon(if (sink.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, stringResource(R.string.volume_mute))
                }
                Slider(
                    value = value,
                    onValueChange = { value = it },
                    onValueChangeFinished = { plugin.setVolume(deviceId, sink.name, value.toInt()) },
                    valueRange = 0f..sink.maxVolume.toFloat().coerceAtLeast(1f),
                )
            }
        }
    }
}
