package br.com.capivapp.connect.plugin

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Estado de um plugin por aparelho, observável pela interface. */
class DeviceStates<T> {
    private val flow = MutableStateFlow<Map<String, T>>(emptyMap())
    val state: StateFlow<Map<String, T>> = flow.asStateFlow()

    operator fun get(deviceId: String): T? = flow.value[deviceId]

    operator fun set(deviceId: String, value: T) = flow.update { it + (deviceId to value) }

    fun update(deviceId: String, initial: () -> T, change: (T) -> T) =
        flow.update { it + (deviceId to change(it[deviceId] ?: initial())) }

    fun remove(deviceId: String) = flow.update { it - deviceId }
}
