package com.maxkendall.freecast

import android.app.Application
import android.util.Log
import com.maxkendall.freecast.cast.NetworkMonitor
import com.maxkendall.freecast.cast.Prefs
import com.maxkendall.freecast.cast.SpeakerRepository
import com.maxkendall.freecast.util.DiagLog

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
        if (BuildConfig.DEBUG) DiagLog.mirror = { Log.d("Freecast", it) }
        prefs = Prefs(this)
        network = NetworkMonitor(this).also { it.start() }
        speakers = SpeakerRepository(this, network, prefs)
    }
}
