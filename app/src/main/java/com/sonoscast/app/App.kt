package com.sonoscast.app

import android.app.Application
import android.util.Log
import com.sonoscast.app.cast.NetworkMonitor
import com.sonoscast.app.cast.Prefs
import com.sonoscast.app.cast.SpeakerRepository
import com.sonoscast.app.util.DiagLog

class App : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var network: NetworkMonitor
        private set
    lateinit var speakers: SpeakerRepository
        private set

    override fun onCreate() {
        super.onCreate()
        DiagLog.mirror = { Log.d("SonosCast", it) }
        prefs = Prefs(this)
        network = NetworkMonitor(this).also { it.start() }
        speakers = SpeakerRepository(this, network, prefs)
    }
}
