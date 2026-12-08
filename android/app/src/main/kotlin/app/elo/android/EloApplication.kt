package app.elo.android

import android.app.Application

class EloApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Elo.init(this)
    }
}
