package com.maxkendall.speakercast.cast

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Process
import com.maxkendall.speakercast.audio.StallFiller
import com.maxkendall.speakercast.util.DiagLog

/**
 * Captures what other apps are playing (media, games, "unknown" usage) as 16-bit stereo PCM.
 *
 * Audio is read in non-blocking mode on a dedicated high-priority thread so the same loop
 * can also inject silence whenever the system delivers nothing - see [StallFiller].
 */
class AudioCapture(
    private val projection: MediaProjection,
    private val sampleRate: Int,
    private val onPcm: (pcm: ShortArray, frames: Int) -> Unit,
    private val onError: (String) -> Unit,
) {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    /** @throws SecurityException / UnsupportedOperationException / IllegalStateException if capture can't start. */
    @SuppressLint("MissingPermission") // RECORD_AUDIO is checked by the activity before the service starts.
    fun start() {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBytes = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        // Half a second of headroom so a briefly descheduled reader never loses samples.
        val bufferBytes = maxOf(minBytes * 4, sampleRate * BYTES_PER_FRAME / 2)
        val audioRecord = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferBytes)
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord.release()
            throw IllegalStateException("AudioRecord failed to initialise")
        }
        audioRecord.startRecording()
        if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            audioRecord.release()
            throw IllegalStateException("AudioRecord did not start")
        }
        record = audioRecord
        running = true
        DiagLog.log("Capture started: $sampleRate Hz stereo 16-bit, buffer $bufferBytes bytes")
        thread = Thread({ loop(audioRecord) }, "speakercast-capture").apply { start() }
    }

    private fun loop(audioRecord: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buffer = ShortArray(sampleRate / 50 * 2 * 4) // up to 80 ms per read
        val silence = ShortArray(buffer.size)
        val filler = StallFiller(sampleRate)
        var injecting = false
        try {
            while (running) {
                val shorts = audioRecord.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                val now = System.nanoTime()
                if (shorts > 0) {
                    if (injecting) {
                        injecting = false
                        DiagLog.log("Capture: audio is flowing again")
                    }
                    filler.onData(now)
                    onPcm(buffer, shorts / 2)
                    // More may be waiting; only sleep when we got less than a full buffer.
                    if (shorts == buffer.size) continue
                } else if (shorts < 0) {
                    if (running) onError("Audio capture failed (code $shorts)")
                    return
                } else {
                    var due = filler.silenceFramesDue(now)
                    if (due > 0 && !injecting) {
                        injecting = true
                        DiagLog.log("Capture: no audio from the system, sending silence")
                    }
                    while (due > 0) {
                        val n = minOf(due, silence.size / 2)
                        onPcm(silence, n)
                        due -= n
                    }
                }
                Thread.sleep(POLL_MS)
            }
        } catch (_: InterruptedException) {
        } catch (e: RuntimeException) {
            if (running) onError("Audio capture failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun stop() {
        running = false
        thread?.let {
            it.interrupt()
            try {
                it.join(1000)
            } catch (_: InterruptedException) {
            }
        }
        thread = null
        record?.let {
            try {
                it.stop()
            } catch (_: RuntimeException) {
            }
            it.release()
        }
        record = null
    }

    companion object {
        private const val BYTES_PER_FRAME = 4
        private const val POLL_MS = 10L
    }
}
