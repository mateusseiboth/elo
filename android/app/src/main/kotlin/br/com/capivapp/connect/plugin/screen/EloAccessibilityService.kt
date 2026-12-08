package br.com.capivapp.connect.plugin.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import br.com.capivapp.connect.stream.ScreenMetrics
import br.com.capivapp.connect.protocol.Packet

/**
 * Recebe toques e teclas do PC durante o espelhamento. Gestos viram traços contínuos
 * (`willContinue`), botões viram ações globais e texto vai para o campo em foco.
 */
class EloAccessibilityService : AccessibilityService() {
    private var stroke: GestureDescription.StrokeDescription? = null
    private var lastPoint: Pair<Float, Float>? = null
    private var lastTime = 0L

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    private val actions: Map<String, (Packet) -> Unit> = mapOf(
        "down" to { packet -> touch(packet, Phase.DOWN) },
        "move" to { packet -> touch(packet, Phase.MOVE) },
        "up" to { packet -> touch(packet, Phase.UP) },
        "back" to { _ -> performGlobalAction(GLOBAL_ACTION_BACK) },
        "home" to { _ -> performGlobalAction(GLOBAL_ACTION_HOME) },
        "recents" to { _ -> performGlobalAction(GLOBAL_ACTION_RECENTS) },
        "key" to { packet -> pressKey(packet.string("key")) },
    )

    fun apply(packet: Packet) {
        packet.string("text")?.let {
            typeText(it)
            return
        }
        actions[packet.string("action")]?.invoke(packet)
    }

    private enum class Phase { DOWN, MOVE, UP }

    @Synchronized
    private fun touch(packet: Packet, phase: Phase) {
        val point = toScreen(packet.double("x") ?: return, packet.double("y") ?: return)
        val now = SystemClock.uptimeMillis()
        if (phase == Phase.DOWN) {
            stroke = null
            lastPoint = point
            lastTime = now
            return
        }
        val from = lastPoint ?: point
        val duration = (now - lastTime).coerceIn(MIN_SEGMENT_MS, MAX_SEGMENT_MS)
        val path = Path().apply {
            moveTo(from.first, from.second)
            lineTo(point.first, point.second)
        }
        val continues = phase == Phase.MOVE
        val next = stroke?.continueStroke(path, 0, duration, continues)
            ?: GestureDescription.StrokeDescription(path, 0, duration, continues)
        dispatchGesture(GestureDescription.Builder().addStroke(next).build(), null, null)
        stroke = next.takeIf { continues }
        lastPoint = point.takeIf { continues }
        lastTime = now
    }

    private fun toScreen(x: Double, y: Double): Pair<Float, Float> {
        val (width, height) = ScreenMetrics.realSize(this)
        return (x.coerceIn(0.0, 1.0) * width).toFloat() to (y.coerceIn(0.0, 1.0) * height).toFloat()
    }

    private fun focusedInput(): AccessibilityNodeInfo? = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    private fun typeText(text: String) {
        val node = focusedInput() ?: return
        val current = node.text?.toString().orEmpty().takeUnless { node.isShowingHintText }.orEmpty()
        setText(node, current + text)
    }

    private fun setText(node: AccessibilityNodeInfo, text: String) {
        val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    /** Teclas especiais: o que a acessibilidade consegue fazer sem teclado físico. */
    private val keys: Map<String, () -> Unit> = mapOf(
        "backspace" to { focusedInput()?.let { node -> setText(node, node.text?.toString().orEmpty().dropLast(1)) } },
        "enter" to { pressEnter() },
        "escape" to { performGlobalAction(GLOBAL_ACTION_BACK) },
        "tab" to { focusedInput()?.focusSearch(android.view.View.FOCUS_FORWARD)?.performAction(AccessibilityNodeInfo.ACTION_FOCUS) },
        "left" to { moveCursor(-1) },
        "right" to { moveCursor(1) },
        "up" to { pressDpad(up = true) },
        "down" to { pressDpad(up = false) },
    )

    private fun pressEnter() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        focusedInput()?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    private fun pressDpad(up: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        performGlobalAction(if (up) GLOBAL_ACTION_DPAD_UP else GLOBAL_ACTION_DPAD_DOWN)
    }

    private fun pressKey(key: String?) {
        keys[key]?.invoke()
    }

    private fun moveCursor(delta: Int) {
        val node = focusedInput() ?: return
        val length = node.text?.length ?: 0
        val position = (node.textSelectionEnd.coerceAtLeast(0) + delta).coerceIn(0, length)
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, position)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, position)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    companion object {
        private const val MIN_SEGMENT_MS = 10L
        private const val MAX_SEGMENT_MS = 200L

        @Volatile var instance: EloAccessibilityService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val component = ComponentName(context, EloAccessibilityService::class.java)
            return enabled.split(':').mapNotNull(ComponentName::unflattenFromString).any { it == component }
        }
    }
}
