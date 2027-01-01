package dev.wkim.dama

import android.app.Application

class DamaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Session.start(this)
        Downloads.start(this)
        Updates.start(this)
    }
}
