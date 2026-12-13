package br.com.capivapp.connect.core

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import java.util.Locale

/**
 * Idioma do app. Vazio segue o idioma do sistema. No Android 13+ a escolha mora no sistema
 * (`LocaleManager`, a mesma lista de Configurações > Idioma do app). Antes disso, o app guarda a
 * escolha e aplica a cada contexto em `attachBaseContext`.
 */
object AppLocale {
    const val SYSTEM = ""
    const val ENGLISH = "en"
    const val PORTUGUESE = "pt-BR"

    val choices = listOf(SYSTEM, ENGLISH, PORTUGUESE)

    private const val PREFS = "elo_locale"
    private const val KEY_TAG = "tag"

    private val hasSystemSupport = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun current(context: Context): String {
        if (!hasSystemSupport) return readStored(context)
        val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
        return if (locales.isEmpty) SYSTEM else matchChoice(locales.get(0))
    }

    fun set(activity: Activity, tag: String) {
        if (hasSystemSupport) return setSystem(activity, tag)
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY_TAG, tag) }
        activity.recreate()
    }

    /** Contexto com o idioma escolhido. No Android 13+ o sistema já cuida disso. */
    fun wrap(base: Context): Context {
        if (hasSystemSupport) return base
        val tag = readStored(base)
        if (tag == SYSTEM) return base
        val config = android.content.res.Configuration(base.resources.configuration)
        config.setLocales(LocaleList(Locale.forLanguageTag(tag)))
        return base.createConfigurationContext(config)
    }

    private fun setSystem(context: Context, tag: String) {
        val locales = if (tag == SYSTEM) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        context.getSystemService(LocaleManager::class.java).applicationLocales = locales
    }

    private fun readStored(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TAG, SYSTEM) ?: SYSTEM

    private fun matchChoice(locale: Locale): String =
        choices.firstOrNull { it != SYSTEM && Locale.forLanguageTag(it).language == locale.language } ?: SYSTEM
}
