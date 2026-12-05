package com.maxkendall.speakercast.cast

import android.media.projection.MediaProjection
import com.maxkendall.speakercast.audio.FlacPcmEncoder
import com.maxkendall.speakercast.audio.PcmEncoder
import com.maxkendall.speakercast.audio.StreamFormat
import com.maxkendall.speakercast.audio.WavPcmEncoder
import com.maxkendall.speakercast.audio.newFramer
import com.maxkendall.speakercast.sonos.CastUri
import com.maxkendall.speakercast.sonos.SoapFaultException
import com.maxkendall.speakercast.sonos.SonosClient
import com.maxkendall.speakercast.sonos.Speaker
import com.maxkendall.speakercast.sonos.TransportInfo
import com.maxkendall.speakercast.stream.StreamBuffer
import com.maxkendall.speakercast.stream.StreamServer
import com.maxkendall.speakercast.stream.StreamStats
import com.maxkendall.speakercast.util.DiagLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.security.SecureRandom

/**
 * One cast from start to finish: capture -> encoder -> ring buffer -> HTTP server, plus the
 * Sonos control conversation and all recovery logic (Wi-Fi changes, speaker hiccups).
 *
 * The audio pipeline runs for the whole session. The HTTP server and the Sonos transport
 * are (re)established every time the Wi-Fi link changes.
 */
class CastSession(
    private val network: NetworkMonitor,
    private val speakers: SpeakerRepository,
    private val projection: MediaProjection,
    private val initialTarget: Speaker,
    private val format: StreamFormat,
    private val sampleRate: Int,
    private val scope: CoroutineScope,
    /** Called exactly once, on the main thread, when the session is over. */
    private val onFinished: (CastStatus) -> Unit,
) {
    private val token = newToken()
    private val stats = StreamStats()
    private var buffer: StreamBuffer? = null
    private var encoder: PcmEncoder? = null
    private var capture: AudioCapture? = null
    private var job: Job? = null
    @Volatile private var target = initialTarget
    @Volatile private var activeClient: SonosClient? = null
    @Volatile private var captureError: String? = null
    private var finished = false

    private sealed interface Outcome {
        class Finished(val status: CastStatus) : Outcome
        class Retry(val reason: String) : Outcome
    }

    private class Fatal(val userMessage: String) : Exception(userMessage)

    fun start() {
        job = scope.launch {
            CastState.status.value = CastStatus.Starting(target.name)
            val status = try {
                withContext(Dispatchers.IO) {
                    startPipeline()
                    supervise()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Fatal) {
                CastStatus.Error(e.userMessage)
            } catch (e: Exception) {
                DiagLog.log("Session crashed: $e")
                CastStatus.Error("Something went wrong (${e.message ?: e.javaClass.simpleName}).")
            }
            finish(status, stopSpeaker = false)
        }
    }

    /** Ends the session from outside (Stop button, notification, system revoked capture). */
    fun stop(status: CastStatus = CastStatus.Idle()) {
        scope.launch {
            job?.cancel()
            finish(status, stopSpeaker = true)
        }
    }

    /**
     * Last-resort synchronous teardown for when the service is destroyed without a normal
     * finish (the coroutine scope is about to be cancelled). Does not talk to the speaker.
     */
    fun shutdownNow() {
        if (finished) return
        finished = true
        job?.cancel()
        releasePipeline()
    }

    private fun releasePipeline() {
        capture?.stop()
        capture = null
        buffer?.close()
        try {
            encoder?.close()
        } catch (_: RuntimeException) {
        }
        encoder = null
    }

    /** Main-thread only. Idempotent. */
    private suspend fun finish(status: CastStatus, stopSpeaker: Boolean) {
        if (finished) return
        finished = true
        DiagLog.log("Session finished: $status")
        val client = activeClient
        withContext(Dispatchers.IO) {
            releasePipeline()
            if (stopSpeaker && client != null) {
                // Only stop the speaker if it is still playing *our* stream.
                withTimeoutOrNull(3000) {
                    runInterruptible {
                        try {
                            if (CastUri.isOurs(client.currentUri(), token)) client.stop()
                        } catch (e: IOException) {
                            DiagLog.log("Could not stop speaker: ${e.message}")
                        }
                    }
                }
            }
        }
        onFinished(status)
    }

    // --- Audio pipeline ---------------------------------------------------------------------

    private fun startPipeline() {
        val probe: PcmEncoder
        val sink: (ByteArray) -> Unit = { chunk -> buffer?.put(chunk) }
        try {
            probe = when (format) {
                StreamFormat.FLAC -> FlacPcmEncoder(sampleRate, sink)
                StreamFormat.WAV -> WavPcmEncoder(sampleRate, sink)
                StreamFormat.AAC -> AacPcmEncoder(sampleRate, AAC_BITRATE, sink)
            }
        } catch (e: RuntimeException) {
            throw Fatal("This phone's AAC encoder could not be started. Try Lossless quality.")
        }
        encoder = probe
        buffer = StreamBuffer((RING_MILLIS / probe.chunkMillis.coerceAtLeast(1)).coerceAtLeast(8))
        val audioCapture = AudioCapture(
            projection, sampleRate,
            onPcm = { pcm, frames -> probe.write(pcm, frames) },
            onError = { message -> captureError = message },
        )
        try {
            audioCapture.start()
        } catch (e: SecurityException) {
            throw Fatal("Android did not allow audio capture. Allow the microphone permission and try again.")
        } catch (e: RuntimeException) {
            DiagLog.log("Capture start failed: $e")
            throw Fatal("Could not start audio capture (${e.message ?: e.javaClass.simpleName}).")
        }
        capture = audioCapture
    }

    // --- Connection supervision -------------------------------------------------------------

    private suspend fun supervise(): CastStatus {
        var connectedOnce = false
        var startAttempts = 0
        var troubleSince = 0L
        while (true) {
            val link = network.wifi.value ?: run {
                if (connectedOnce) {
                    CastState.status.value = CastStatus.Reconnecting(target.name, "Waiting for Wi-Fi")
                }
                troubleSince = 0L // time without Wi-Fi has its own, longer limit
                withTimeoutOrNull(if (connectedOnce) WIFI_WAIT_MS else INITIAL_WIFI_WAIT_MS) {
                    network.wifi.filterNotNull().first()
                }
            } ?: return CastStatus.Error(
                if (connectedOnce) "Wi-Fi didn't come back, so casting stopped."
                else "Connect to the same Wi-Fi as your Sonos speaker, then try again."
            )

            val outcome = try {
                runOnLink(link) {
                    connectedOnce = true
                    troubleSince = 0L
                }
            } catch (e: Fatal) {
                Outcome.Finished(CastStatus.Error(e.userMessage))
            } catch (e: IOException) {
                Outcome.Retry(e.message ?: "Network error")
            }

            when (outcome) {
                is Outcome.Finished -> return outcome.status
                is Outcome.Retry -> {
                    DiagLog.log("Retrying: ${outcome.reason}")
                    val now = StreamStats.nowMs()
                    if (!connectedOnce) {
                        if (++startAttempts >= MAX_START_ATTEMPTS) {
                            return CastStatus.Error("Couldn't start casting to ${target.name}: ${outcome.reason}.")
                        }
                    } else {
                        if (troubleSince == 0L) troubleSince = now
                        // Only count time against the limit while Wi-Fi is actually up.
                        if (network.wifi.value != null && now - troubleSince > RECONNECT_LIMIT_MS) {
                            return CastStatus.Error("Lost the connection to ${target.name}.")
                        }
                        CastState.status.value = CastStatus.Reconnecting(target.name, outcome.reason)
                    }
                    delay(RETRY_DELAY_MS)
                }
            }
        }
    }

    private suspend fun runOnLink(link: WifiLink, onConnected: () -> Unit): Outcome {
        val ring = buffer ?: throw Fatal("Audio pipeline is not running.")
        val chunkMs = encoder?.chunkMillis?.coerceAtLeast(1) ?: 20
        val server = StreamServer(
            buffer = ring,
            format = format,
            framerFactory = { format.newFramer(sampleRate) },
            token = token,
            prebufferChunks = PREBUFFER_MILLIS / chunkMs,
            stats = stats,
            log = DiagLog::log,
        )
        try {
            val port = runInterruptible { server.start(link.address) }
            val speaker = locateTarget(link)
            target = speaker
            val client = speakers.clientFor(speaker.coordinatorHost, link)
            val castUri = CastUri.build(format, link.hostAddress, port, server.path)
            DiagLog.log("Casting ${format.id} to ${speaker.name} (${speaker.coordinatorHost}) from ${castUri.uri}")
            runInterruptible { issuePlay(client, castUri) }
            activeClient = client
            onConnected()
            CastState.status.value = CastStatus.Casting(speaker.name)
            return monitor(client, link, castUri)
        } finally {
            server.stop()
        }
    }

    /**
     * Finds the current coordinator for the chosen room. The cached address is tried first;
     * if the speaker does not answer there (e.g. new DHCP lease) a full discovery is run.
     */
    private suspend fun locateTarget(link: WifiLink): Speaker {
        val wanted = initialTarget.id
        val cached = target
        try {
            val groups = runInterruptible { speakers.clientFor(cached.coordinatorHost, link).zoneGroups() }
            Speaker.find(Speaker.fromGroups(groups), wanted)?.let { return it.copy(model = cached.model) }
        } catch (e: SoapFaultException) {
            // Very large households refuse GetZoneGroupState; the player itself is reachable.
            return cached
        } catch (e: IOException) {
            DiagLog.log("${cached.name} did not answer at ${cached.coordinatorHost}: ${e.message}")
        }
        val found = Speaker.find(speakers.refresh(), wanted)
            ?: throw IOException("${cached.name} was not found on this Wi-Fi")
        // refresh() keeps stale entries when nothing answers, so prove the player is there.
        try {
            runInterruptible { speakers.clientFor(found.coordinatorHost, link).transportInfo() }
        } catch (e: SoapFaultException) {
            // It answered; good enough.
        } catch (e: IOException) {
            throw IOException("${found.name} is not responding")
        }
        return found
    }

    private fun issuePlay(client: SonosClient, castUri: CastUri) {
        try {
            try {
                client.setAvTransportUri(castUri.uri, castUri.metadata)
            } catch (e: SoapFaultException) {
                DiagLog.log("SetAVTransportURI with metadata failed (${e.errorCode}); retrying without")
                client.setAvTransportUri(castUri.uri, "")
            }
            try {
                client.play()
            } catch (e: SoapFaultException) {
                // The player can briefly refuse Play while it is still loading the new URI.
                DiagLog.log("Play refused (${e.errorCode}); retrying once")
                Thread.sleep(800)
                client.play()
            }
        } catch (e: SoapFaultException) {
            throw Fatal(describeFault(e))
        }
    }

    private fun describeFault(e: SoapFaultException): String = when (e.errorCode) {
        714 -> "The speaker doesn't accept this format. Try the other quality setting."
        716 -> "The speaker couldn't reach this phone. Check both are on the same Wi-Fi network " +
            "and that the router doesn't isolate wireless devices."
        800, 701 -> "The speaker can't switch to the stream right now. Try again in a moment."
        else -> "The speaker refused the stream (error ${e.errorCode ?: e.httpStatus}). " +
            "Try the other quality setting."
    }

    /** Polls the speaker until something ends or disturbs the cast. */
    private suspend fun monitor(client: SonosClient, link: WifiLink, castUri: CastUri): Outcome {
        var failures = 0
        var playRetries = 0
        var lastPlayAt = StreamStats.nowMs()
        var playingSince = 0L
        var stableOnce = false
        while (true) {
            delay(POLL_MS)
            captureError?.let { return Outcome.Finished(CastStatus.Error(it)) }
            if (network.wifi.value != link) return Outcome.Retry("Wi-Fi changed")

            val polled: Pair<TransportInfo, String>? = try {
                runInterruptible { client.transportInfo() to client.currentUri() }
            } catch (e: IOException) {
                null
            }
            if (polled == null) {
                if (++failures >= MAX_POLL_FAILURES) return Outcome.Retry("Speaker is not responding")
                continue
            }
            failures = 0
            val (info, uri) = polled

            if (!CastUri.isOurs(uri, token)) {
                DiagLog.log("Speaker now plays something else: $uri")
                // Deliberately no Stop command: the speaker is playing what the user chose.
                activeClient = null
                return Outcome.Finished(CastStatus.Idle("${target.name} switched to another source."))
            }

            val now = StreamStats.nowMs()
            if (info.isPlaying) {
                if (info.state == TransportInfo.PLAYING) {
                    if (playingSince == 0L) playingSince = now
                    if (now - playingSince > STABLE_MS && stats.activeClients.get() > 0) {
                        stableOnce = true
                        playRetries = 0
                    }
                }
                // "Playing" but nobody is fetching the stream: the speaker is stuck.
                val lastActivity = maxOf(lastPlayAt, stats.lastWriteAt)
                if (stats.activeClients.get() == 0 && now - lastActivity > NO_CLIENT_LIMIT_MS) {
                    if (playRetries >= MAX_PLAY_RETRIES) return Outcome.Finished(CastStatus.Error(NOT_PLAYING))
                    playRetries++
                    DiagLog.log("Speaker is not pulling the stream; re-sending (attempt $playRetries)")
                    runInterruptible { issuePlay(client, castUri) }
                    lastPlayAt = now
                    playingSince = 0L
                }
            } else if (info.isStopped) {
                playingSince = 0L
                val justStarted = now - lastPlayAt < STARTUP_GRACE_MS
                val recentStall = stats.lastStallAt != 0L && now - stats.lastStallAt < STALL_WINDOW_MS
                val failed = info.status.isNotEmpty() && info.status != "OK"
                DiagLog.log(
                    "Speaker state ${info.state}/${info.status} " +
                        "(justStarted=$justStarted stall=$recentStall stable=$stableOnce)"
                )
                if (justStarted || recentStall || failed || !stableOnce) {
                    // Looks like a hiccup rather than a decision by the user: try again.
                    if (playRetries >= MAX_PLAY_RETRIES) return Outcome.Finished(CastStatus.Error(NOT_PLAYING))
                    playRetries++
                    delay(500L * playRetries)
                    runInterruptible { issuePlay(client, castUri) }
                    lastPlayAt = StreamStats.nowMs()
                } else {
                    return Outcome.Finished(CastStatus.Idle("Stopped from the Sonos app."))
                }
            }
        }
    }

    companion object {
        const val AAC_BITRATE = 320_000
        private const val RING_MILLIS = 4000
        private const val PREBUFFER_MILLIS = 2000
        private const val POLL_MS = 2000L
        private const val RETRY_DELAY_MS = 2000L
        private const val INITIAL_WIFI_WAIT_MS = 8000L
        private const val WIFI_WAIT_MS = 10 * 60_000L
        private const val RECONNECT_LIMIT_MS = 3 * 60_000L
        private const val MAX_START_ATTEMPTS = 2
        private const val MAX_POLL_FAILURES = 3
        private const val MAX_PLAY_RETRIES = 3
        private const val STARTUP_GRACE_MS = 12_000L
        private const val STABLE_MS = 8000L
        private const val STALL_WINDOW_MS = 20_000L
        private const val NO_CLIENT_LIMIT_MS = 15_000L
        private const val NOT_PLAYING =
            "The speaker wouldn't play the stream. Try the other quality setting."

        private fun newToken(): String {
            val bytes = ByteArray(8)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
