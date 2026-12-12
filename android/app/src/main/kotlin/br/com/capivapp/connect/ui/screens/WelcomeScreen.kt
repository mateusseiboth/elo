package br.com.capivapp.connect.ui.screens

import android.Manifest
import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.plugin.sms.SmsPlugin
import br.com.capivapp.connect.plugin.telephony.TelephonyPlugin
import br.com.capivapp.connect.ui.IconBadge
import br.com.capivapp.connect.ui.Navigator
import br.com.capivapp.connect.ui.Route
import br.com.capivapp.connect.ui.rememberPermissionRequest

/** Um pedido da tela de primeiro uso: a função, para que serve e as permissões que ela usa. */
private class Ask(val icon: ImageVector, val title: Int, val description: Int, val explanation: Int, val permissions: List<String>)

private fun buildAsks(): List<Ask> = listOfNotNull(
    Ask(Icons.Rounded.Sms, R.string.plugin_sms, R.string.welcome_sms, R.string.permission_sms, Elo.plugins.get<SmsPlugin>().permissions),
    Ask(
        Icons.Rounded.Call,
        R.string.plugin_telephony,
        R.string.welcome_calls,
        R.string.permission_calls,
        Elo.plugins.get<TelephonyPlugin>().permissions,
    ),
    buildNotificationAsk(),
)

private fun buildNotificationAsk(): Ask? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    return Ask(
        Icons.Rounded.Notifications,
        R.string.welcome_notifications,
        R.string.welcome_notifications_text,
        R.string.permission_notifications,
        listOf(Manifest.permission.POST_NOTIFICATIONS),
    )
}

/**
 * Primeira tela do app: pede as permissões de SMS, chamadas e notificações logo de cara, cada uma
 * com a explicação antes do diálogo do sistema. Sem isso o pedido só aparecia com um PC pareado,
 * e a revisão da Play não chegava a vê-lo.
 */
@Composable
fun WelcomeScreen(nav: Navigator) {
    val asks = remember { buildAsks() }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                WelcomeHeader()
                asks.forEach { AskCard(it) }
            }
            Button(onClick = { onStart(nav) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_start)) }
        }
    }
}

private fun onStart(nav: Navigator) {
    Elo.onboarding.finish()
    nav.reset(listOf(Route.Devices))
}

@Composable
private fun WelcomeHeader() {
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        IconBadge(
            Icons.Rounded.Devices,
            size = 72.dp,
            container = MaterialTheme.colorScheme.primaryContainer,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.welcome_text),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AskCard(ask: Ask) {
    val state = rememberPermissionRequest(ask.permissions, ask.explanation)
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            IconBadge(ask.icon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(ask.title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(ask.description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Crossfade(state.granted, label = "permission") { granted ->
                if (granted) {
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = stringResource(R.string.welcome_granted),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp),
                    )
                    return@Crossfade
                }
                FilledTonalButton(onClick = state.request) { Text(stringResource(R.string.action_allow)) }
            }
        }
    }
}
