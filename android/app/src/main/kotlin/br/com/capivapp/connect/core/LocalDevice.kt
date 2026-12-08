package br.com.capivapp.connect.core

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import androidx.core.content.edit
import br.com.capivapp.connect.protocol.DeviceType
import br.com.capivapp.connect.protocol.Identity
import br.com.capivapp.connect.protocol.PROTOCOL_VERSION
import br.com.capivapp.connect.protocol.generateDeviceId
import br.com.capivapp.connect.protocol.isValidDeviceId
import br.com.capivapp.connect.protocol.sanitizeDeviceName

/** Identidade deste celular: id fixo, nome e tipo. */
class LocalDevice(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val deviceId: String = readOrCreateDeviceId()

    var deviceName: String
        get() = prefs.getString(KEY_NAME, null) ?: findSystemName()
        set(value) = prefs.edit { putString(KEY_NAME, sanitizeDeviceName(value)) }

    val deviceType: DeviceType
        get() = if (isTablet()) DeviceType.TABLET else DeviceType.PHONE

    fun buildIdentity(incoming: List<String>, outgoing: List<String>): Identity = Identity(
        deviceId = deviceId,
        deviceName = deviceName,
        deviceType = deviceType,
        protocolVersion = PROTOCOL_VERSION,
        incomingCapabilities = incoming,
        outgoingCapabilities = outgoing,
    )

    private fun readOrCreateDeviceId(): String {
        val stored = prefs.getString(KEY_ID, null)
        if (stored != null && isValidDeviceId(stored)) return stored
        return generateDeviceId().also { prefs.edit { putString(KEY_ID, it) } }
    }

    private fun findSystemName(): String {
        val systemName = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        return sanitizeDeviceName(systemName ?: android.os.Build.MODEL)
    }

    private fun isTablet(): Boolean {
        val layout = context.resources.configuration.screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK
        return layout >= Configuration.SCREENLAYOUT_SIZE_LARGE
    }

    private companion object {
        const val PREFS = "elo_local_device"
        const val KEY_ID = "device_id"
        const val KEY_NAME = "device_name"
    }
}
