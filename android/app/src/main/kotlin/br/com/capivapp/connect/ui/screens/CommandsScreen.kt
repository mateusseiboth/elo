package br.com.capivapp.connect.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.plugin.runcommand.RunCommandPlugin
import br.com.capivapp.connect.ui.EloTopBar
import br.com.capivapp.connect.ui.Navigator

@Composable
fun CommandsScreen(nav: Navigator, deviceId: String) {
    val plugin = Elo.plugins.get<RunCommandPlugin>()
    val commands by plugin.commands.state.collectAsStateWithLifecycle()
    val outputs by plugin.output.state.collectAsStateWithLifecycle()
    val list = commands[deviceId].orEmpty()
    val output = outputs[deviceId]
    Scaffold(topBar = { EloTopBar(stringResource(R.string.card_commands), onBack = nav::back) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            if (list.isEmpty()) item { Text(stringResource(R.string.commands_empty), Modifier.padding(16.dp)) }
            items(list, key = { it.key }) { command ->
                ListItem(
                    modifier = Modifier.clickable { plugin.run(deviceId, command.key) },
                    leadingContent = { Icon(Icons.Rounded.Terminal, contentDescription = null) },
                    headlineContent = { Text(command.name) },
                    supportingContent = { Text(command.command, fontFamily = FontFamily.Monospace) },
                )
            }
            output?.takeIf { it.lines.isNotEmpty() }?.let { result ->
                item {
                    Card(Modifier.padding(16.dp)) {
                        Text(result.lines.joinToString("\n"), Modifier.padding(12.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
