package br.com.capivapp.connect.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.core.AppLocale
import br.com.capivapp.connect.core.NotificationChannels
import br.com.capivapp.connect.ui.EloTopBar
import br.com.capivapp.connect.ui.Navigator
import br.com.capivapp.connect.ui.SectionTitle

/** Nome do aparelho e liga/desliga de cada função. */
@Composable
fun SettingsScreen(nav: Navigator) {
    val enabled by Elo.plugins.enabled.collectAsStateWithLifecycle()
    Scaffold(topBar = { EloTopBar(stringResource(R.string.settings_title), onBack = nav::back) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item { DeviceNameField() }
            item { LanguageRow() }
            item { ServiceNotificationRow() }
            item { SectionTitle(stringResource(R.string.settings_functions)) }
            items(Elo.plugins.all, key = { it.key }) { plugin ->
                ListItem(
                    headlineContent = { Text(stringResource(plugin.titleRes)) },
                    supportingContent = { Text(stringResource(plugin.descriptionRes)) },
                    trailingContent = {
                        Switch(checked = plugin.key in enabled, onCheckedChange = { Elo.plugins.setEnabled(plugin.key, it) })
                    },
                )
            }
            item {
                Text(
                    stringResource(R.string.settings_device_id, Elo.localDevice.deviceId),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

private val languageLabels = mapOf(
    AppLocale.SYSTEM to R.string.language_system,
    AppLocale.ENGLISH to R.string.language_english,
    AppLocale.PORTUGUESE to R.string.language_portuguese,
)

/** Idioma do app: padrão do sistema, inglês ou português. */
@Composable
private fun LanguageRow() {
    val activity = LocalActivity.current ?: return
    var expanded by remember { mutableStateOf(false) }
    val current = AppLocale.current(activity)
    ListItem(
        headlineContent = { Text(stringResource(R.string.settings_language)) },
        trailingContent = {
            TextButton(onClick = { expanded = true }) { Text(stringResource(languageLabels.getValue(current))) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                AppLocale.choices.forEach { tag ->
                    DropdownMenuItem(
                        text = { Text(stringResource(languageLabels.getValue(tag))) },
                        onClick = {
                            expanded = false
                            if (tag != current) AppLocale.set(activity, tag)
                        },
                    )
                }
            }
        },
    )
}

/** Atalho para desligar o canal da notificação do serviço (o serviço segue rodando). */
@Composable
private fun ServiceNotificationRow() {
    val context = LocalContext.current
    ListItem(
        headlineContent = { Text(stringResource(R.string.settings_service_notification)) },
        supportingContent = { Text(stringResource(R.string.settings_service_notification_description)) },
        trailingContent = {
            TextButton(onClick = {
                val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, NotificationChannels.SERVICE)
                context.startActivity(intent)
            }) { Text(stringResource(R.string.action_disable)) }
        },
    )
}

@Composable
private fun DeviceNameField() {
    var name by remember { mutableStateOf(Elo.localDevice.deviceName) }
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(32) },
            label = { Text(stringResource(R.string.settings_device_name)) },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = {
            Elo.localDevice.deviceName = name
            name = Elo.localDevice.deviceName
            Elo.registry.reconnectAll()
        }) { Text(stringResource(R.string.action_save)) }
    }
}
