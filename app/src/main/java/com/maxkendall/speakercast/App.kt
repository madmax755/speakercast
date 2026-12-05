package com.maxkendall.speakercast

import android.app.Application
import android.util.Log
import com.maxkendall.speakercast.cast.NetworkMonitor
import com.maxkendall.speakercast.cast.Prefs
import com.maxkendall.speakercast.cast.SpeakerRepository
import com.maxkendall.speakercast.util.DiagLog

class App : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var network: NetworkMonitor
        private set
    lateinit var speakers: SpeakerRepository
        private set

    override fun onCreate() {
        super.onCreate()
        // The diagnostic log lives in memory only; it is mirrored to logcat in debug builds.
        if (BuildConfig.DEBUG) DiagLog.mirror = { Log.d("Speakercast", it) }
        prefs = Prefs(this)
        network = NetworkMonitor(this).also { it.start() }
        speakers = SpeakerRepository(this, network, prefs)
    }
}
