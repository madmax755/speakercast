package com.maxkendall.speakercast.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.maxkendall.speakercast.App
import com.maxkendall.speakercast.audio.Quality
import com.maxkendall.speakercast.audio.formatFor
import com.maxkendall.speakercast.cast.CastService
import com.maxkendall.speakercast.cast.CastState
import com.maxkendall.speakercast.cast.CastStatus
import com.maxkendall.speakercast.sonos.LanAddress
import com.maxkendall.speakercast.sonos.Speaker
import com.maxkendall.speakercast.util.DiagLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

data class UiState(
    val status: CastStatus = CastStatus.Idle(),
    val speakers: List<Speaker> = emptyList(),
    val scanning: Boolean = false,
    val selected: Speaker? = null,
    val quality: Quality = Quality.LOSSLESS,
    val preferWav: Boolean = false,
    /** Sonos volume 0-100, or null while unknown/unreachable. */
    val volume: Int? = null,
    val wifiConnected: Boolean = false,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as App
    private val prefs = app.prefs

    private data class Local(
        val selectedId: String?,
        val quality: Quality,
        val preferWav: Boolean,
        val volume: Int?,
    )

    private val local = MutableStateFlow(Local(prefs.selectedSpeakerId, prefs.quality, prefs.preferWav, null))

    /** One-shot messages for the snackbar. */
    private val _messages = MutableStateFlow<String?>(null)
    val messages: StateFlow<String?> = _messages

    /** Set when the Quick Settings tile asked us to start casting right away. */
    private val _autoCast = MutableStateFlow(false)
    val autoCast: StateFlow<Boolean> = _autoCast

    val state: StateFlow<UiState> = combine(
        CastState.status, app.speakers.speakers, app.speakers.scanning, app.network.wifi, local
    ) { status, speakers, scanning, wifi, l ->
        UiState(
            status = status,
            speakers = speakers,
            scanning = scanning,
            selected = Speaker.find(speakers, l.selectedId) ?: speakers.singleOrNull(),
            quality = l.quality,
            preferWav = l.preferWav,
            volume = l.volume,
            wifiConnected = wifi != null,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, UiState())

    private var volumePollJob: Job? = null
    private var volumeSetJob: Job? = null
    private var lastVolumeChangeAt = 0L

    init {
        // Rescan whenever Wi-Fi (re)connects or changes.
        viewModelScope.launch {
            app.network.wifi.map { it?.hostAddress }.distinctUntilChanged().collect { address ->
                if (address != null) app.speakers.refresh()
            }
        }
        // Forget the volume when the target changes; the poller fetches the new one.
        viewModelScope.launch {
            state.map { it.selected?.id to it.selected?.coordinatorHost }.distinctUntilChanged().collect {
                local.update { it.copy(volume = null) }
                refreshVolume()
            }
        }
    }

    fun consumeMessage() {
        _messages.value = null
    }

    fun showMessage(text: String) {
        _messages.value = text
    }

    fun requestAutoCast() {
        _autoCast.value = true
    }

    fun consumeAutoCast() {
        _autoCast.value = false
    }

    fun rescan() {
        viewModelScope.launch {
            if (app.network.wifi.value == null) {
                showMessage("Connect to Wi-Fi to find your Sonos speaker.")
                return@launch
            }
            val found = app.speakers.refresh()
            if (found.isEmpty()) showMessage("No Sonos speakers found on this Wi-Fi.")
        }
    }

    fun select(speaker: Speaker) {
        prefs.selectedSpeakerId = speaker.id
        local.update { it.copy(selectedId = speaker.id) }
    }

    fun setQuality(quality: Quality) {
        prefs.quality = quality
        local.update { it.copy(quality = quality) }
    }

    fun setPreferWav(preferWav: Boolean) {
        prefs.preferWav = preferWav
        local.update { it.copy(preferWav = preferWav) }
    }

    fun addSpeakerByAddress(input: String) {
        val host = input.trim()
        if (LanAddress.parseIpv4(host) == null) {
            showMessage("Enter an IP address like 192.168.1.50.")
            return
        }
        if (!LanAddress.isLocal(host)) {
            showMessage(NOT_LOCAL_MESSAGE)
            return
        }
        viewModelScope.launch {
            try {
                val room = app.speakers.addManualHost(host)
                showMessage("Added $room.")
            } catch (e: IOException) {
                showMessage("No Sonos speaker answered at $host.")
            }
        }
    }

    // --- Casting ----------------------------------------------------------------------------

    /** Called with the result of the system's capture-consent dialog. */
    fun startCast(resultCode: Int, data: Intent) {
        val current = state.value
        val speaker = current.selected
        if (speaker == null) {
            showMessage("Choose a speaker first.")
            return
        }
        // Remember the choice even if it was auto-selected.
        prefs.selectedSpeakerId = speaker.id
        local.update { it.copy(selectedId = speaker.id) }
        CastState.status.value = CastStatus.Starting(speaker.name)
        try {
            CastService.start(app, resultCode, data, speaker, formatFor(current.quality, current.preferWav))
        } catch (e: RuntimeException) {
            DiagLog.log("Could not start service: $e")
            CastState.status.value = CastStatus.Error("Android didn't allow casting to start. Please try again.")
        }
    }

    fun stopCast() = CastService.stop(app)

    fun dismissError() {
        if (!CastState.status.value.isActive) CastState.status.value = CastStatus.Idle()
    }

    // --- Volume -----------------------------------------------------------------------------

    /** Poll the speaker's volume while the screen is visible so the slider tracks other controllers. */
    fun setVisible(visible: Boolean) {
        volumePollJob?.cancel()
        if (!visible) return
        volumePollJob = viewModelScope.launch {
            while (isActive) {
                // Don't fight the user's finger: skip polls right after a local change.
                if (System.currentTimeMillis() - lastVolumeChangeAt > 2500) refreshVolume()
                delay(VOLUME_POLL_MS)
            }
        }
    }

    private suspend fun refreshVolume() {
        val speaker = state.value.selected ?: return
        if (app.network.wifi.value == null) return
        val volume = withContext(Dispatchers.IO) {
            try {
                val client = app.speakers.clientFor(speaker.coordinatorHost)
                if (speaker.isGroup) client.getGroupVolume() else client.getVolume()
            } catch (e: IOException) {
                null
            }
        }
        if (state.value.selected?.id == speaker.id && System.currentTimeMillis() - lastVolumeChangeAt > 2500) {
            local.update { it.copy(volume = volume) }
        }
    }

    /** Slider moved: update the UI immediately and send the latest value (coalescing drags). */
    fun setVolume(volume: Int) {
        val speaker = state.value.selected ?: return
        lastVolumeChangeAt = System.currentTimeMillis()
        local.update { it.copy(volume = volume) }
        volumeSetJob?.cancel()
        volumeSetJob = viewModelScope.launch {
            delay(VOLUME_DEBOUNCE_MS)
            withContext(Dispatchers.IO) {
                try {
                    val client = app.speakers.clientFor(speaker.coordinatorHost)
                    if (speaker.isGroup) client.setGroupVolume(volume) else client.setVolume(volume)
                } catch (e: IOException) {
                    DiagLog.log("Set volume failed: ${e.message}")
                }
            }
        }
    }

    companion object {
        private const val VOLUME_POLL_MS = 3000L
        private const val VOLUME_DEBOUNCE_MS = 120L
        const val NOT_LOCAL_MESSAGE =
            "Speakercast only connects to speakers on your local network. " +
                "Use the speaker's local address, like 192.168.1.50 or 10.0.0.20."
    }
}
