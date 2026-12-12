package br.com.capivapp.connect.core

import android.content.Context
import androidx.core.content.edit

/** Lembra se a tela de primeiro uso já foi vista. */
class Onboarding(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val isDone: Boolean
        get() = prefs.getBoolean(KEY_DONE, false)

    fun finish() = prefs.edit { putBoolean(KEY_DONE, true) }

    private companion object {
        const val PREFS = "elo_onboarding"
        const val KEY_DONE = "done"
    }
}
