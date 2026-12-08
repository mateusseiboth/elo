package br.com.capivapp.connect.plugin

import android.content.Context
import br.com.capivapp.connect.plugin.battery.BatteryPlugin
import br.com.capivapp.connect.plugin.camera.CameraPlugin
import br.com.capivapp.connect.plugin.clipboard.ClipboardPlugin
import br.com.capivapp.connect.plugin.connectivity.ConnectivityReportPlugin
import br.com.capivapp.connect.plugin.findmyphone.FindMyPhonePlugin
import br.com.capivapp.connect.plugin.gallery.GalleryBrowserPlugin
import br.com.capivapp.connect.plugin.gallery.GalleryServerPlugin
import br.com.capivapp.connect.plugin.mousepad.MousePadPlugin
import br.com.capivapp.connect.plugin.mpris.MprisReceiverPlugin
import br.com.capivapp.connect.plugin.mpris.MprisRemotePlugin
import br.com.capivapp.connect.plugin.notifications.NotificationsPlugin
import br.com.capivapp.connect.plugin.notifications.PcNotificationsPlugin
import br.com.capivapp.connect.plugin.ping.PingPlugin
import br.com.capivapp.connect.plugin.runcommand.RunCommandPlugin
import br.com.capivapp.connect.plugin.screen.ScreenPlugin
import br.com.capivapp.connect.plugin.share.SharePlugin
import br.com.capivapp.connect.plugin.sms.SmsPlugin
import br.com.capivapp.connect.plugin.systemvolume.SystemVolumePlugin
import br.com.capivapp.connect.plugin.telephony.TelephonyPlugin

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
