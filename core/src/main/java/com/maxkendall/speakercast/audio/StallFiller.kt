package com.maxkendall.speakercast.audio

/**
 * Decides when to synthesise silence so the stream never starves.
 *
 * Playback capture may deliver nothing at all while no app is playing. A network speaker
 * that stops receiving data gives up on the stream, so after [thresholdMs] without captured
 * audio we emit silence at exactly real-time rate until audio returns.
 *
 * Silence is only ever inserted during a complete stall - never to "catch up" with the
 * wall clock - so small clock drift between the audio hardware and the system clock can
 * not introduce gaps into music.
 */
class StallFiller(private val sampleRate: Int, private val thresholdMs: Long = 400) {
    private var lastDataNs = Long.MIN_VALUE
    private var filledUntilNs = 0L

    /** Call whenever real audio was captured. */
    fun onData(nowNs: Long) {
        lastDataNs = nowNs
        filledUntilNs = nowNs
    }

    /** Number of silent frames to emit now (0 while audio is flowing). */
    fun silenceFramesDue(nowNs: Long): Int {
        if (lastDataNs == Long.MIN_VALUE) {
            // Nothing captured yet: start the clock.
            onData(nowNs)
            return 0
        }
        if (nowNs - lastDataNs < thresholdMs * 1_000_000) return 0
        val frames = (nowNs - filledUntilNs) * sampleRate / 1_000_000_000L
        if (frames <= 0) return 0
        // Advance by exactly the emitted duration so rounding never accumulates.
        filledUntilNs += frames * 1_000_000_000L / sampleRate
        return frames.coerceAtMost(sampleRate.toLong()).toInt()
    }
}
