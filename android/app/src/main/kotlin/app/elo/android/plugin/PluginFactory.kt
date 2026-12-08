package app.elo.android.plugin

import android.content.Context
import app.elo.android.plugin.battery.BatteryPlugin
import app.elo.android.plugin.camera.CameraPlugin
import app.elo.android.plugin.clipboard.ClipboardPlugin
import app.elo.android.plugin.connectivity.ConnectivityReportPlugin
import app.elo.android.plugin.findmyphone.FindMyPhonePlugin
import app.elo.android.plugin.gallery.GalleryBrowserPlugin
import app.elo.android.plugin.gallery.GalleryServerPlugin
import app.elo.android.plugin.mousepad.MousePadPlugin
import app.elo.android.plugin.mpris.MprisReceiverPlugin
import app.elo.android.plugin.mpris.MprisRemotePlugin
import app.elo.android.plugin.notifications.NotificationsPlugin
import app.elo.android.plugin.notifications.PcNotificationsPlugin
import app.elo.android.plugin.ping.PingPlugin
import app.elo.android.plugin.runcommand.RunCommandPlugin
import app.elo.android.plugin.screen.ScreenPlugin
import app.elo.android.plugin.share.SharePlugin
import app.elo.android.plugin.sms.SmsPlugin
import app.elo.android.plugin.systemvolume.SystemVolumePlugin
import app.elo.android.plugin.telephony.TelephonyPlugin

/** Monta a lista de plugins. A ordem é a das Configurações. */
object PluginFactory {
    fun create(context: Context): List<Plugin> = listOf(
        BatteryPlugin(context),
        ClipboardPlugin(context),
        SharePlugin(context),
        NotificationsPlugin(context),
        PcNotificationsPlugin(context),
        MprisRemotePlugin(context),
        MprisReceiverPlugin(context),
        TelephonyPlugin(context),
        SmsPlugin(context),
        GalleryServerPlugin(context),
        GalleryBrowserPlugin(context),
        FindMyPhonePlugin(context),
        MousePadPlugin(),
        RunCommandPlugin(),
        SystemVolumePlugin(),
        ConnectivityReportPlugin(context),
        CameraPlugin(context),
        ScreenPlugin(context),
        PingPlugin(context),
    )
}
