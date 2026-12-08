package br.com.capivapp.connect.core

import android.util.Log

/** Executa e engole o erro, registrando no log: para limpeza e chamadas de sistema opcionais. */
inline fun runQuietly(block: () -> Unit) {
    try {
        block()
    } catch (error: Exception) {
        Log.d("Elo", "ignorado: ${error.message}")
    }
}
