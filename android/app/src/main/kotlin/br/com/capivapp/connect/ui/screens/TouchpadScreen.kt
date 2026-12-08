package br.com.capivapp.connect.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.R
import br.com.capivapp.connect.plugin.mousepad.MouseClick
import br.com.capivapp.connect.plugin.mousepad.MousePadPlugin
import br.com.capivapp.connect.plugin.mousepad.SpecialKeys
import br.com.capivapp.connect.ui.Navigator

private const val SENSITIVITY = 1.6f
private const val SCROLL_SENSITIVITY = 0.4f

/** Touchpad em tela cheia: arrastar move, toque clica, toque longo é botão direito, dois dedos rolam. */
@Composable
fun TouchpadScreen(nav: Navigator, deviceId: String) {
    val plugin = Elo.plugins.get<MousePadPlugin>()
    val haptics = LocalHapticFeedback.current
    var keyboardOpen by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back)) }
                Text(stringResource(R.string.card_touchpad), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                FilledTonalIconButton(onClick = { keyboardOpen = !keyboardOpen }) { Icon(Icons.Rounded.Keyboard, stringResource(R.string.touchpad_keyboard)) }
            }
            TouchArea(Modifier.weight(1f), plugin, deviceId, haptics)
            MouseButtons(plugin, deviceId, haptics)
            AnimatedVisibility(keyboardOpen) { RemoteKeyboard(plugin, deviceId) }
        }
    }
}

@Composable
private fun TouchArea(modifier: Modifier, plugin: MousePadPlugin, deviceId: String, haptics: HapticFeedback) {
    Box(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.extraLarge)
            .pointerInput(deviceId) {
                detectTapGestures(
                    onTap = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        plugin.click(deviceId, MouseClick.SINGLE)
                    },
                    onDoubleTap = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        plugin.click(deviceId, MouseClick.DOUBLE)
                    },
                    onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        plugin.click(deviceId, MouseClick.RIGHT)
                    },
                )
            }
            .pointerInput(deviceId) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        val delta = pressed.first().positionChange()
                        if (delta.x == 0f && delta.y == 0f) continue
                        when {
                            pressed.size >= 2 -> plugin.scroll(deviceId, delta.x * SCROLL_SENSITIVITY, delta.y * SCROLL_SENSITIVITY)
                            else -> plugin.move(deviceId, delta.x * SENSITIVITY, delta.y * SENSITIVITY)
                        }
                        pressed.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.TouchApp, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(48.dp))
            Text(stringResource(R.string.touchpad_hint), color = MaterialTheme.colorScheme.outline, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun MouseButtons(plugin: MousePadPlugin, deviceId: String, haptics: HapticFeedback) {
    val buttons = listOf(R.string.mouse_left to MouseClick.SINGLE, R.string.mouse_middle to MouseClick.MIDDLE, R.string.mouse_right to MouseClick.RIGHT)
    Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        buttons.forEach { (label, click) ->
            FilledTonalButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    plugin.click(deviceId, click)
                },
                modifier = Modifier.weight(1f).fillMaxSize(),
                shape = MaterialTheme.shapes.large,
            ) { Text(stringResource(label)) }
        }
    }
}

/**
 * Teclado remoto: cada letra digitada vai na hora para o PC; apagar no celular apaga no PC.
 * O campo guarda um espaço sentinela para perceber o apagar mesmo vazio.
 */
@Composable
private fun RemoteKeyboard(plugin: MousePadPlugin, deviceId: String) {
    var field by remember { mutableStateOf(TextFieldValue(SENTINEL, TextRange(1))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = field,
            onValueChange = { value ->
                sendDiff(plugin, deviceId, value.text)
                field = TextFieldValue(SENTINEL, TextRange(1))
            },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            placeholder = { Text(stringResource(R.string.touchpad_type)) },
            singleLine = true,
            shape = MaterialTheme.shapes.large,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { plugin.pressSpecial(deviceId, SpecialKeys.ENTER) }),
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            specialKeys.forEach { (label, code) ->
                FilledTonalButton(onClick = { plugin.pressSpecial(deviceId, code) }) { Text(stringResource(label)) }
            }
        }
    }
}

/** O campo sempre volta a ter só o sentinela: o que sobra é o que foi digitado agora. */
private fun sendDiff(plugin: MousePadPlugin, deviceId: String, text: String) {
    if (!text.startsWith(SENTINEL)) {
        plugin.pressSpecial(deviceId, SpecialKeys.BACKSPACE)
        return
    }
    val typed = text.removePrefix(SENTINEL)
    if (typed.isNotEmpty()) plugin.typeText(deviceId, typed)
}

private const val SENTINEL = " "

private val specialKeys = listOf(
    R.string.key_enter to SpecialKeys.ENTER,
    R.string.key_backspace to SpecialKeys.BACKSPACE,
    R.string.key_escape to SpecialKeys.ESCAPE,
    R.string.key_tab to SpecialKeys.TAB,
    R.string.key_left to SpecialKeys.LEFT,
    R.string.key_up to SpecialKeys.UP,
    R.string.key_down to SpecialKeys.DOWN,
    R.string.key_right to SpecialKeys.RIGHT,
)
