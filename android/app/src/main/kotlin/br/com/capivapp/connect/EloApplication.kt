package br.com.capivapp.connect

import android.content.Context
import br.com.capivapp.connect.core.AppLocale
import android.app.Application

class EloApplication : Application() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate() {
        super.onCreate()
        Elo.init(this)
    }
}
