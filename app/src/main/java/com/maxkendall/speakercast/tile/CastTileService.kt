package com.maxkendall.speakercast.tile

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.maxkendall.speakercast.R
import com.maxkendall.speakercast.cast.CastService
import com.maxkendall.speakercast.cast.CastState
import com.maxkendall.speakercast.cast.CastStatus
import com.maxkendall.speakercast.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Quick Settings tile: stops an active cast, or opens the app to start one.
 *
 * Starting always goes through the activity because Android requires fresh screen-capture
 * consent for every MediaProjection session (the token is single-use on Android 14+).
 */
class CastTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listening: Job? = null

    override fun onStartListening() {
        listening?.cancel()
        listening = scope.launch { CastState.status.collect(::render) }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun render(status: CastStatus) {
        val tile = qsTile ?: return
        tile.state = if (status.isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        val subtitle = when (status) {
            is CastStatus.Casting -> status.speaker
            is CastStatus.Starting -> getString(R.string.tile_starting)
            is CastStatus.Reconnecting -> getString(R.string.tile_reconnecting)
            else -> getString(R.string.tile_off)
        }
        tile.subtitle = subtitle
        tile.contentDescription = "${getString(R.string.tile_label)}: $subtitle"
        tile.updateTile()
    }

    override fun onClick() {
        if (CastState.status.value.isActive) {
            CastService.stop(this)
            return
        }
        val launch = { openAppToCast() }
        if (isLocked) unlockAndRun(launch) else launch()
    }

    private fun openAppToCast() {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_CAST_FROM_TILE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this, 2, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        } catch (_: RuntimeException) {
        }
    }
}
