package br.com.capivapp.connect.plugin.notifications

import br.com.capivapp.connect.core.runQuietly
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import br.com.capivapp.connect.R
import br.com.capivapp.connect.device.Device
import br.com.capivapp.connect.link.OutgoingPayload
import br.com.capivapp.connect.plugin.PacketHandler
import br.com.capivapp.connect.plugin.Plugin
import br.com.capivapp.connect.plugin.devicesAccepting
import br.com.capivapp.connect.protocol.Packet
import br.com.capivapp.connect.protocol.PacketTypes
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Resposta pendente de uma notificação que aceita texto. */
private class Repliable(val intent: PendingIntent, val inputs: List<RemoteInput>)

/** Espelha as notificações do celular no PC, com ações e resposta. */
class NotificationsPlugin(private val context: Context) : Plugin(), EloNotificationListener.Sink {
    override val key = "notifications"
    override val titleRes = R.string.plugin_notifications
    override val descriptionRes = R.string.plugin_notifications_description
    override val outgoingTypes = setOf(PacketTypes.NOTIFICATION)
    override val handlers = mapOf(
        PacketTypes.NOTIFICATION_REQUEST to PacketHandler { device, packet, _ -> onRequest(device, packet) },
        PacketTypes.NOTIFICATION_ACTION to PacketHandler { _, packet, _ -> onAction(packet) },
        PacketTypes.NOTIFICATION_REPLY to PacketHandler { _, packet, _ -> onReply(packet) },
    )

    private val actions = ConcurrentHashMap<String, List<Notification.Action>>()
    private val replies = ConcurrentHashMap<String, Repliable>()
    private val sentIcons = ConcurrentHashMap<String, String>()

    override fun onStart(context: Context) {
        EloNotificationListener.sink = this
    }

    override fun onStop(context: Context) {
        if (EloNotificationListener.sink === this) EloNotificationListener.sink = null
    }

    override fun onListenerReady(listener: EloNotificationListener) = Unit

    /** Ao conectar, o PC recebe as notificações que já estavam na tela, em silêncio. */
    override fun onConnected(device: Device) = sendExisting(device)

    private fun sendExisting(device: Device) {
        val listener = EloNotificationListener.current.value ?: return
        val active = runCatching { listener.activeNotifications }.getOrNull().orEmpty()
        active.forEach { sbn -> buildPacket(sbn, silent = true)?.let { send(device, it) } }
    }

    override fun onPosted(sbn: StatusBarNotification) {
        val built = buildPacket(sbn, silent = false) ?: return
        devicesAccepting(PacketTypes.NOTIFICATION).forEach { send(it, built) }
    }

    override fun onRemoved(sbn: StatusBarNotification) {
        actions.remove(sbn.key)
        sentIcons.keys.removeAll { it.endsWith("|${sbn.key}") }
        val packet = Packet.create(PacketTypes.NOTIFICATION) {
            put("id", sbn.key)
            put("isCancel", true)
        }
        devicesAccepting(PacketTypes.NOTIFICATION).forEach { it.send(packet) }
    }

    /** O ícone só vai quando muda; o hash vai sempre, para o PC usar o que já tem. */
    private fun send(device: Device, built: BuiltNotification) {
        val icon = built.icon
        val hash = built.iconHash
        val iconKey = "${device.id}|${built.key}"
        if (icon == null || hash == null || sentIcons.put(iconKey, hash) == hash) {
            device.send(built.packet)
            return
        }
        device.sendWithPayload(built.packet, OutgoingPayload(icon.size.toLong()) { icon.inputStream() })
    }

    private class BuiltNotification(val key: String, val packet: Packet, val icon: ByteArray?, val iconHash: String?)

    private fun isMirrorable(sbn: StatusBarNotification): Boolean {
        val notification = sbn.notification
        val blockedFlags = Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_ONGOING_EVENT or
            Notification.FLAG_LOCAL_ONLY or Notification.FLAG_GROUP_SUMMARY
        if (notification.flags and blockedFlags != 0) return false
        // Controles de mídia vão pelo plugin de mídia.
        if (notification.category == Notification.CATEGORY_TRANSPORT) return false
        if (sbn.packageName == context.packageName) return false
        return runCatching { !context.packageManager.isPackageSuspended(sbn.packageName) }.getOrDefault(true)
    }

    private fun buildPacket(sbn: StatusBarNotification, silent: Boolean): BuiltNotification? {
        if (!isMirrorable(sbn)) return null
        val notification = sbn.notification
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        val iconBytes = extractIcon(sbn)?.let(::toPng)
        val iconHash = iconBytes?.let(::md5)
        val replyId = registerReply(notification)
        val packet = Packet.create(PacketTypes.NOTIFICATION) {
            put("id", sbn.key)
            put("appName", appName(sbn.packageName))
            put("title", title)
            put("text", text)
            put("ticker", listOf(title, text).filter { it.isNotEmpty() }.joinToString(": "))
            put("isClearable", sbn.isClearable)
            put("time", sbn.postTime.toString())
            put("silent", silent)
            iconHash?.let { put("payloadHash", it) }
            replyId?.let { put("requestReplyId", it) }
            putActions(sbn.key, notification)
            putConversation(extras)
        }
        return BuiltNotification(sbn.key, packet, iconBytes, iconHash)
    }

    private fun JsonObjectBuilder.putActions(key: String, notification: Notification) {
        val usable = notification.actions.orEmpty().filter { it.title != null && it.remoteInputs.isNullOrEmpty() }
        if (usable.isEmpty()) return
        actions[key] = usable
        putJsonArray("actions") { usable.forEach { add(it.title.toString()) } }
    }

    private fun JsonObjectBuilder.putConversation(extras: Bundle) {
        @Suppress("DEPRECATION")
        val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.filterIsInstance<Bundle>().orEmpty()
        if (messages.isEmpty()) return
        putJsonArray("conversation") {
            messages.forEach { message ->
                addJsonObject {
                    put("sender", message.getCharSequence("sender")?.toString() ?: context.getString(R.string.unknown_sender))
                    put("content", message.getCharSequence("text")?.toString().orEmpty())
                }
            }
        }
    }

    private fun registerReply(notification: Notification): String? {
        val action = notification.actions.orEmpty().firstOrNull { !it.remoteInputs.isNullOrEmpty() && it.actionIntent != null } ?: return null
        val id = UUID.randomUUID().toString()
        replies[id] = Repliable(action.actionIntent, action.remoteInputs.toList())
        return id
    }

    private fun appName(packageName: String): String = runCatching {
        val info = context.packageManager.getApplicationInfo(packageName, 0)
        context.packageManager.getApplicationLabel(info).toString()
    }.getOrDefault(packageName)

    private fun extractIcon(sbn: StatusBarNotification): Bitmap? = runCatching {
        val foreign = context.createPackageContext(sbn.packageName, 0)
        val icon: Icon = sbn.notification.getLargeIcon() ?: sbn.notification.smallIcon ?: return null
        icon.loadDrawable(foreign)?.let(::toBitmap)
    }.getOrNull()

    private fun toBitmap(drawable: Drawable): Bitmap {
        val size = drawable.intrinsicWidth.takeIf { it in 65..128 } ?: ICON_SIZE
        val bitmap = createBitmap(size, size)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        return bitmap
    }

    private fun toPng(bitmap: Bitmap): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }.toByteArray()

    private fun md5(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun onRequest(device: Device, packet: Packet) {
        packet.string("cancel")?.let { key ->
            runQuietly { EloNotificationListener.current.value?.cancelNotification(key) }
            return
        }
        if (packet.bool("request") == true) sendExisting(device)
    }

    private fun onAction(packet: Packet) {
        val key = packet.string("key") ?: return
        val action = findAction(actions[key].orEmpty(), packet.int("actionIndex"), packet.string("action")) ?: return
        runCatching { sendForUser(action.actionIntent) }.onFailure { Log.w(TAG, "ação falhou", it) }
    }

    /**
     * A ação tocada no PC: pela posição na lista enviada ("actionIndex"), conferida pelo título caso a
     * notificação tenha mudado; só pelo título para quem não manda a posição (KDE Connect, versões antigas).
     */
    private fun findAction(usable: List<Notification.Action>, index: Int?, title: String?): Notification.Action? {
        val byIndex = index?.let(usable::getOrNull)?.takeIf { title == null || it.title.toString() == title }
        return byIndex ?: usable.firstOrNull { it.title.toString() == title }
    }

    private fun onReply(packet: Packet) {
        val id = packet.string("requestReplyId") ?: return
        val message = packet.string("message") ?: return
        val repliable = replies.remove(id) ?: return
        val results = Bundle().apply { repliable.inputs.forEach { putCharSequence(it.resultKey, message) } }
        val intent = Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        RemoteInput.addResultsToIntent(repliable.inputs.toTypedArray(), intent, results)
        runCatching { sendForUser(repliable.intent, intent) }.onFailure { Log.w(TAG, "resposta falhou", it) }
    }

    /**
     * O toque foi no PC. Sem opção, o Android 14+ barra na hora a ação que abre uma tela (BAL) e dá a
     * este app só o direito de iniciar serviço. Com a opção, a tela abre quando o Android deixa este
     * app abrir uma: com o app visível ou logo depois de sair dele. Com a tela apagada, bloqueada ou
     * outro app na frente, um app da Play Store continua barrado (só app do sistema, companion
     * associado ou com sobreposição passa). Ações de transmissão e serviço (marcar como lida,
     * arquivar, responder) não passam por essa regra.
     */
    private fun sendForUser(pending: PendingIntent, fillIn: Intent? = null) =
        pending.send(context, 0, fillIn, null, null, null, backgroundStartOptions())

    // ALLOW_ALWAYS (Android 16+) inclui tudo o que ALLOW_IF_VISIBLE libera; o Android 14 e 15 só
    // conhecem ALLOWED.
    @Suppress("DEPRECATION")
    private fun backgroundStartOptions(): Bundle? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA -> optionsWith(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> optionsWith(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        else -> null
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun optionsWith(mode: Int): Bundle =
        ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle()

    private companion object {
        const val TAG = "Elo/Notifications"
        const val ICON_SIZE = 96
    }
}
