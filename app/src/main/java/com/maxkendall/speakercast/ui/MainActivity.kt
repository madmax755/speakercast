package com.maxkendall.speakercast.ui

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxkendall.speakercast.App
import com.maxkendall.speakercast.BuildConfig
import com.maxkendall.speakercast.cast.CastService
import com.maxkendall.speakercast.util.DiagLog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)

        setContent {
            SpeakercastTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                val message by viewModel.messages.collectAsStateWithLifecycle()
                val autoCast by viewModel.autoCast.collectAsStateWithLifecycle()

                val projectionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    val data = result.data
                    if (result.resultCode == Activity.RESULT_OK && data != null) {
                        viewModel.startCast(result.resultCode, data)
                    } else {
                        viewModel.showMessage("Speakercast needs that permission to hear what's playing.")
                    }
                }

                fun askForCapture() {
                    try {
                        projectionLauncher.launch(captureIntent())
                    } catch (e: RuntimeException) {
                        DiagLog.log("Could not open capture consent: $e")
                        viewModel.showMessage("This device doesn't support audio capture.")
                    }
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    // Notifications are optional; only the audio permission is required.
                    if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
                        askForCapture()
                    } else if (!ActivityCompat.shouldShowRequestPermissionRationale(
                            this, Manifest.permission.RECORD_AUDIO
                        )
                    ) {
                        viewModel.showMessage(PERMISSION_SETTINGS_HINT)
                    } else {
                        viewModel.showMessage("Android requires the audio recording permission to capture sound.")
                    }
                }

                var showDisclosure by rememberSaveable { mutableStateOf(false) }

                fun requestPermissionsAndCapture() {
                    val missing = buildList {
                        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) add(Manifest.permission.RECORD_AUDIO)
                        val prefs = (application as App).prefs
                        if (Build.VERSION.SDK_INT >= 33 &&
                            !hasPermission(Manifest.permission.POST_NOTIFICATIONS) &&
                            !prefs.askedNotificationPermission
                        ) {
                            prefs.askedNotificationPermission = true
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    if (missing.isEmpty()) askForCapture() else permissionLauncher.launch(missing.toTypedArray())
                }

                fun startCastFlow() {
                    if (viewModel.state.value.selected == null) {
                        viewModel.showMessage("Choose a speaker first.")
                        return
                    }
                    // Prominent disclosure: shown once, before any permission or capture prompt.
                    if (!(application as App).prefs.captureDisclosureShown) {
                        showDisclosure = true
                    } else {
                        requestPermissionsAndCapture()
                    }
                }

                LaunchedEffect(autoCast) {
                    if (autoCast) {
                        viewModel.consumeAutoCast()
                        // Give the cached speaker list a moment to load on a cold start.
                        withTimeoutOrNull(1500) { viewModel.state.first { it.selected != null } }
                        if (!viewModel.state.value.status.isActive) startCastFlow()
                    }
                }

                MainScreen(
                    state = state,
                    message = message,
                    onMessageShown = viewModel::consumeMessage,
                    onMessageAction = ::openAppSettings,
                    onCastClick = { if (state.status.isActive) viewModel.stopCast() else startCastFlow() },
                    onSelectSpeaker = viewModel::select,
                    onQualityChange = viewModel::setQuality,
                    onVolumeChange = viewModel::setVolume,
                    onRescan = viewModel::rescan,
                    onAddByAddress = viewModel::addSpeakerByAddress,
                    onPreferWavChange = viewModel::setPreferWav,
                    onCopyLog = ::copyLog,
                    batteryOptimised = !isIgnoringBatteryOptimisations(),
                    onOpenBatterySettings = ::openBatterySettings,
                    onDismissError = viewModel::dismissError,
                    versionName = BuildConfig.VERSION_NAME,
                    onOpenLink = ::openLink,
                )

                if (showDisclosure) {
                    CaptureDisclosureDialog(
                        onContinue = {
                            showDisclosure = false
                            (application as App).prefs.captureDisclosureShown = true
                            requestPermissionsAndCapture()
                        },
                        onDismiss = { showDisclosure = false },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == ACTION_CAST_FROM_TILE) {
            intent.action = Intent.ACTION_MAIN // don't repeat on recreation
            viewModel.requestAutoCast()
        }
    }

    override fun onStart() {
        super.onStart()
        isVisible = true
        viewModel.setVisible(true)
        getSystemService(NotificationManager::class.java).cancel(CastService.ENDED_NOTIFICATION_ID)
    }

    override fun onStop() {
        isVisible = false
        viewModel.setVisible(false)
        super.onStop()
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * The system consent dialog. On Android 14+ we ask for the whole display up front: the
     * "single app" option makes no sense for audio and would only add a confusing extra step.
     */
    private fun captureIntent(): Intent {
        val manager = getSystemService(MediaProjectionManager::class.java)
        return if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
    }

    private fun openAppSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            )
        } catch (_: RuntimeException) {
        }
    }

    private fun isIgnoringBatteryOptimisations(): Boolean =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    /**
     * Opens the system's battery-optimisation list, where the user can exempt the app
     * themselves. This needs no permission (unlike the direct exemption request, which
     * Google Play restricts).
     */
    private fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: RuntimeException) {
            openAppSettings()
        }
    }

    private fun openLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: RuntimeException) {
            viewModel.showMessage("No app can open $url")
        }
    }

    private fun copyLog() {
        val header = "Speakercast ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.RELEASE} " +
            "(API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}\n"
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Speakercast log", header + DiagLog.dump()))
        if (Build.VERSION.SDK_INT < 33) viewModel.showMessage("Debug log copied.")
    }

    companion object {
        const val ACTION_CAST_FROM_TILE = "com.maxkendall.speakercast.action.CAST_FROM_TILE"
        const val PERMISSION_SETTINGS_HINT =
            "Audio permission is blocked. Allow \"Microphone\" for Speakercast in Settings."

        /** True while the activity is on screen; lets the service skip redundant notifications. */
        @Volatile var isVisible = false
            private set
    }
}
