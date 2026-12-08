package br.com.capivapp.connect

import android.app.Application

class EloApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Elo.init(this)
    }
}
