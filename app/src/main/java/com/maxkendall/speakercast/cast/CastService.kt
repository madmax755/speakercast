package com.maxkendall.speakercast.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.maxkendall.speakercast.App
import com.maxkendall.speakercast.R
import com.maxkendall.speakercast.audio.StreamFormat
import com.maxkendall.speakercast.sonos.Speaker
import com.maxkendall.speakercast.tile.CastTileService
import com.maxkendall.speakercast.ui.MainActivity
import com.maxkendall.speakercast.util.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service (type mediaProjection) that owns the MediaProjection and the cast
 * session, so casting continues with the app in the background and the screen off.
 */
class CastService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var session: CastSession? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // The user ended capture from the status bar chip / system UI, or Android revoked it.
            DiagLog.log("MediaProjection stopped by the system")
            session?.stop(CastStatus.Idle("Android stopped the audio capture."))
                ?: finishService(CastStatus.Idle("Android stopped the audio capture."))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        scope.launch {
            CastState.status.collect { status ->
                if (status.isActive) {
                    notificationManager().notify(NOTIFICATION_ID, buildOngoingNotification(status))
                }
                requestTileUpdate(this@CastService)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> {
                DiagLog.log("Stop requested")
                val current = session
                if (current != null) current.stop() else finishService(CastStatus.Idle())
            }
            else -> if (session == null) finishService(CastState.status.value.takeUnless { it.isActive } ?: CastStatus.Idle())
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        val speaker = Speaker(
            id = intent.getStringExtra(EXTRA_SPEAKER_ID).orEmpty(),
            name = intent.getStringExtra(EXTRA_SPEAKER_NAME).orEmpty(),
            coordinatorHost = intent.getStringExtra(EXTRA_SPEAKER_HOST).orEmpty(),
            memberIds = intent.getStringArrayListExtra(EXTRA_SPEAKER_MEMBERS).orEmpty(),
        )
        val format = StreamFormat.fromId(intent.getStringExtra(EXTRA_FORMAT)) ?: StreamFormat.FLAC
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        // Android 14+: the mediaProjection foreground service must be running *before*
        // getMediaProjection() is called, and may only start after the user consented.
        // ACTION_START is only ever sent with the result of the system consent dialog
        // (see MainViewModel.startCast), so this never runs without the user's consent.
        try {
            startForeground(
                NOTIFICATION_ID,
                buildOngoingNotification(
                    CastState.status.value.takeIf { it.isActive } ?: CastStatus.Starting(speaker.name)
                ),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } catch (e: RuntimeException) {
            DiagLog.log("startForeground failed: $e")
            finishService(CastStatus.Error("Android didn't allow casting to start. Open the app and try again."))
            return
        }
        if (session != null) {
            // A cast is already running (e.g. double tap); keep it.
            DiagLog.log("Start ignored: already casting")
            return
        }
        if (resultData == null || speaker.id.isEmpty() || speaker.coordinatorHost.isEmpty()) {
            finishService(CastStatus.Error("Couldn't start casting. Please try again."))
            return
        }
        val newProjection = try {
            getSystemService(MediaProjectionManager::class.java).getMediaProjection(resultCode, resultData)
        } catch (e: RuntimeException) {
            DiagLog.log("getMediaProjection failed: $e")
            null
        }
        if (newProjection == null) {
            finishService(CastStatus.Error("Android didn't grant audio capture. Please try again."))
            return
        }
        newProjection.registerCallback(projectionCallback, mainHandler)
        projection = newProjection
        acquireLocks()

        val app = application as App
        val newSession = CastSession(
            network = app.network,
            speakers = app.speakers,
            projection = newProjection,
            initialTarget = speaker,
            format = format,
            sampleRate = captureSampleRate(),
            scope = scope,
            onFinished = ::finishService,
        )
        session = newSession
        DiagLog.log("Starting cast to ${speaker.name} as ${format.id} (Android ${Build.VERSION.SDK_INT}, ${Build.MODEL})")
        newSession.start()
    }

    /**
     * Capture at the phone's native mixer rate when Sonos can play it directly (44.1 or
     * 48 kHz), so no resampling happens anywhere in the chain.
     */
    private fun captureSampleRate(): Int {
        val native = getSystemService(AudioManager::class.java)
            ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        return if (native == 44100) 44100 else 48000
    }

    private fun finishService(status: CastStatus) {
        session = null
        projection?.let {
            try {
                it.unregisterCallback(projectionCallback)
                it.stop()
            } catch (_: RuntimeException) {
            }
        }
        projection = null
        releaseLocks()
        CastState.status.value = status
        stopForeground(STOP_FOREGROUND_REMOVE)
        val reason = when (status) {
            is CastStatus.Error -> status.message
            is CastStatus.Idle -> status.note
            else -> null
        }
        if (reason != null) notifyEnded(reason)
        requestTileUpdate(this)
        stopSelf()
    }

    override fun onDestroy() {
        // Normally everything is already torn down via finishService(); this covers the
        // system destroying the service directly.
        session?.shutdownNow()
        session = null
        projection?.let {
            try {
                it.unregisterCallback(projectionCallback)
                it.stop()
            } catch (_: RuntimeException) {
            }
        }
        projection = null
        releaseLocks()
        if (CastState.status.value.isActive) CastState.status.value = CastStatus.Idle()
        scope.cancel()
        super.onDestroy()
    }

    // --- Locks ------------------------------------------------------------------------------

    private fun acquireLocks() {
        try {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "speakercast::cast")
                .apply {
                    setReferenceCounted(false)
                    acquire()
                }
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= 34) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(mode, "speakercast::wifi")
                .apply {
                    setReferenceCounted(false)
                    acquire()
                }
        } catch (e: RuntimeException) {
            DiagLog.log("Could not acquire locks: $e")
        }
    }

    private fun releaseLocks() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
            wifiLock?.takeIf { it.isHeld }?.release()
        } catch (_: RuntimeException) {
        }
        wakeLock = null
        wifiLock = null
    }

    // --- Notifications ----------------------------------------------------------------------

    private fun notificationManager() = getSystemService(NotificationManager::class.java)

    private fun createChannels() {
        val manager = notificationManager()
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_CASTING, getString(R.string.channel_casting), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun buildOngoingNotification(status: CastStatus): Notification {
        val title = when (status) {
            is CastStatus.Casting -> getString(R.string.status_casting, status.speaker)
            is CastStatus.Reconnecting -> getString(R.string.status_reconnecting, status.speaker)
            is CastStatus.Starting -> getString(R.string.status_starting, status.speaker)
            else -> getString(R.string.app_name)
        }
        val stop = PendingIntent.getService(
            this, 1, stopIntent(this), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_CASTING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(R.drawable.ic_stop, getString(R.string.action_stop), stop)
            .build()
    }

    /** Tells the user why casting ended when they didn't end it themselves in the app. */
    private fun notifyEnded(reason: String) {
        if (MainActivity.isVisible) return
        try {
            notificationManager().notify(
                ENDED_NOTIFICATION_ID,
                NotificationCompat.Builder(this, CHANNEL_ALERTS)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(getString(R.string.notification_ended))
                    .setContentText(reason)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
                    .setContentIntent(openAppIntent())
                    .setAutoCancel(true)
                    .build()
            )
        } catch (_: RuntimeException) {
        }
    }

    companion object {
        const val ACTION_START = "com.maxkendall.speakercast.action.START"
        const val ACTION_STOP = "com.maxkendall.speakercast.action.STOP"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"
        private const val EXTRA_SPEAKER_ID = "speaker_id"
        private const val EXTRA_SPEAKER_NAME = "speaker_name"
        private const val EXTRA_SPEAKER_HOST = "speaker_host"
        private const val EXTRA_SPEAKER_MEMBERS = "speaker_members"
        private const val EXTRA_FORMAT = "format"
        private const val CHANNEL_CASTING = "casting"
        private const val CHANNEL_ALERTS = "alerts"
        private const val NOTIFICATION_ID = 1
        const val ENDED_NOTIFICATION_ID = 2

        /** Starts casting with a fresh (single-use) MediaProjection consent result. */
        fun start(context: Context, resultCode: Int, resultData: Intent, speaker: Speaker, format: StreamFormat) {
            val intent = Intent(context, CastService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, resultData)
                .putExtra(EXTRA_SPEAKER_ID, speaker.id)
                .putExtra(EXTRA_SPEAKER_NAME, speaker.name)
                .putExtra(EXTRA_SPEAKER_HOST, speaker.coordinatorHost)
                .putStringArrayListExtra(EXTRA_SPEAKER_MEMBERS, ArrayList(speaker.memberIds))
                .putExtra(EXTRA_FORMAT, format.id)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopIntent(context: Context): Intent =
            Intent(context, CastService::class.java).setAction(ACTION_STOP)

        /** Safe to call whether or not the service is running. */
        fun stop(context: Context) {
            if (!CastState.status.value.isActive) return
            try {
                context.startService(stopIntent(context))
            } catch (e: RuntimeException) {
                DiagLog.log("Could not deliver stop: $e")
            }
        }

        fun requestTileUpdate(context: Context) {
            try {
                TileService.requestListeningState(context, ComponentName(context, CastTileService::class.java))
            } catch (_: RuntimeException) {
            }
        }
    }
}
