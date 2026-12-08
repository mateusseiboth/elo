package br.com.capivapp.connect.ui

import br.com.capivapp.connect.core.runQuietly
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import br.com.capivapp.connect.R

fun Context.hasPermissions(permissions: List<String>): Boolean =
    permissions.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

/** Estado de um pedido de permissão: confere de novo sempre que a tela volta. */
class PermissionState(val granted: Boolean, val request: () -> Unit)

/**
 * Pede permissões de tempo de execução mostrando antes uma explicação curta. Só é chamado
 * quando a função é usada.
 */
@Composable
fun rememberPermissionRequest(permissions: List<String>, explanation: Int, onGranted: () -> Unit = {}): PermissionState {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.hasPermissions(permissions)) }
    var showExplanation by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = context.hasPermissions(permissions)
        if (granted) onGranted()
    }
    LifecycleResumeEffect(Unit) {
        granted = context.hasPermissions(permissions)
        onPauseOrDispose { }
    }
    if (showExplanation) {
        ExplanationDialog(
            text = stringResource(explanation),
            onConfirm = {
                showExplanation = false
                launcher.launch(permissions.toTypedArray())
            },
            onDismiss = { showExplanation = false },
        )
    }
    return PermissionState(granted) {
        if (context.hasPermissions(permissions)) {
            granted = true
            onGranted()
            return@PermissionState
        }
        showExplanation = true
    }
}

/** Acesso especial que só se concede nas Configurações (ex.: ler notificações). */
@Composable
fun rememberSettingsAccess(
    isGranted: (Context) -> Boolean,
    settingsAction: String,
    explanation: Int,
    title: Int = R.string.permission_title,
    confirm: Int = R.string.action_continue,
): PermissionState {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(isGranted(context)) }
    var showExplanation by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        granted = isGranted(context)
        onPauseOrDispose { }
    }
    if (showExplanation) {
        ExplanationDialog(
            text = stringResource(explanation),
            title = title,
            confirm = confirm,
            onConfirm = {
                showExplanation = false
                runQuietly { context.startActivity(Intent(settingsAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            },
            onDismiss = { showExplanation = false },
        )
    }
    return PermissionState(granted) { showExplanation = true }
}

@Composable
private fun ExplanationDialog(
    text: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    title: Int = R.string.permission_title,
    confirm: Int = R.string.action_continue,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_not_now)) } },
    )
}

const val NOTIFICATION_LISTENER_SETTINGS = Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
