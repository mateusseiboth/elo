package br.com.capivapp.connect.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList

/** Telas do app. */
sealed interface Route {
    data object Welcome : Route

    data object Devices : Route

    data object Settings : Route

    data class Device(val deviceId: String) : Route

    data class Media(val deviceId: String) : Route

    data class Gallery(val deviceId: String) : Route

    data class Touchpad(val deviceId: String) : Route

    data class Commands(val deviceId: String) : Route

    data class Volume(val deviceId: String) : Route
}

/** Pilha de navegação simples: o topo é a tela atual. */
class Navigator(start: List<Route>) {
    val stack: SnapshotStateList<Route> = mutableStateListOf<Route>().apply { addAll(start) }

    val current: Route
        get() = stack.last()

    val canGoBack: Boolean
        get() = stack.size > 1

    fun open(route: Route) {
        stack.add(route)
    }

    fun back() {
        if (canGoBack) stack.removeAt(stack.lastIndex)
    }

    fun reset(routes: List<Route>) {
        stack.clear()
        stack.addAll(routes)
    }
}
