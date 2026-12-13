package br.com.capivapp.connect.ui

import br.com.capivapp.connect.core.AppLocale
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import br.com.capivapp.connect.Elo
import br.com.capivapp.connect.service.EloService
import br.com.capivapp.connect.ui.screens.CommandsScreen
import br.com.capivapp.connect.ui.screens.DeviceScreen
import br.com.capivapp.connect.ui.screens.DevicesScreen
import br.com.capivapp.connect.ui.screens.GalleryScreen
import br.com.capivapp.connect.ui.screens.MediaScreen
import br.com.capivapp.connect.ui.screens.SettingsScreen
import br.com.capivapp.connect.ui.screens.TouchpadScreen
import br.com.capivapp.connect.ui.screens.VolumeScreen
import br.com.capivapp.connect.ui.screens.WelcomeScreen

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    private var navigator: Navigator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        EloService.start(this)
        val start = routesFor(intent)
        setContent {
            EloTheme {
                val nav = remember { Navigator(start).also { navigator = it } }
                BackHandler(enabled = nav.canGoBack) { nav.back() }
                RouteContent(nav)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        navigator?.reset(routesFor(intent))
    }

    private fun routesFor(intent: Intent?): List<Route> {
        if (!Elo.onboarding.isDone) return listOf(Route.Welcome)
        val deviceId = intent?.getStringExtra(EXTRA_DEVICE) ?: return listOf(Route.Devices)
        val base = listOf(Route.Devices, Route.Device(deviceId))
        return if (intent.getStringExtra(EXTRA_SCREEN) == SCREEN_MEDIA) base + Route.Media(deviceId) else base
    }

    companion object {
        private const val EXTRA_DEVICE = "device"
        private const val EXTRA_SCREEN = "screen"
        private const val SCREEN_MEDIA = "media"

        fun openDevice(context: Context, deviceId: String): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_DEVICE, deviceId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun openMedia(context: Context, deviceId: String): Intent = openDevice(context, deviceId).putExtra(EXTRA_SCREEN, SCREEN_MEDIA)
    }
}

/** Troca de tela com deslize: para frente entra pela direita, para trás pela esquerda. */
@Composable
private fun RouteContent(nav: Navigator) {
    AnimatedContent(
        targetState = nav.current to nav.stack.size,
        transitionSpec = {
            val forward = targetState.second >= initialState.second
            val direction = if (forward) 1 else -1
            (slideInHorizontally(tween(320)) { it / 4 * direction } + fadeIn(tween(320)))
                .togetherWith(slideOutHorizontally(tween(320)) { -it / 4 * direction } + fadeOut(tween(200)))
        },
        label = "navigation",
    ) { (route, _) -> Screen(nav, route) }
}

@Composable
private fun Screen(nav: Navigator, route: Route) {
    when (route) {
        Route.Welcome -> WelcomeScreen(nav)
        Route.Devices -> DevicesScreen(nav)
        Route.Settings -> SettingsScreen(nav)
        is Route.Device -> DeviceScreen(nav, route.deviceId)
        is Route.Media -> MediaScreen(nav, route.deviceId)
        is Route.Gallery -> GalleryScreen(nav, route.deviceId)
        is Route.Touchpad -> TouchpadScreen(nav, route.deviceId)
        is Route.Commands -> CommandsScreen(nav, route.deviceId)
        is Route.Volume -> VolumeScreen(nav, route.deviceId)
    }
}
