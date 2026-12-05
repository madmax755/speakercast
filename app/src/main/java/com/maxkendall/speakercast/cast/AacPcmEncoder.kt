package com.maxkendall.speakercast.cast

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import com.maxkendall.speakercast.audio.Adts
import com.maxkendall.speakercast.audio.PcmEncoder
import com.maxkendall.speakercast.util.DiagLog
import java.nio.ByteOrder

/** AAC-LC in ADTS via the platform encoder. Each emitted chunk is one complete ADTS frame. */
class AacPcmEncoder(
    private val sampleRate: Int,
    requestedBitrate: Int,
    private val sink: (ByteArray) -> Unit,
) : PcmEncoder {
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MIME)
    private val info = MediaCodec.BufferInfo()
    private var framesIn = 0L
    private var dropped = false

    override val chunkMillis: Int = 1024 * 1000 / sampleRate

    init {
        try {
            val bitrate = try {
                codec.codecInfo.getCapabilitiesForType(MIME).audioCapabilities
                    ?.bitrateRange?.clamp(requestedBitrate) ?: requestedBitrate
            } catch (_: RuntimeException) {
                requestedBitrate
            }
            val format = MediaFormat.createAudioFormat(MIME, sampleRate, CHANNELS).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            DiagLog.log("AAC encoder ${codec.name} at $bitrate bps")
        } catch (e: RuntimeException) {
            codec.release()
            throw e
        }
    }

    override fun write(pcm: ShortArray, frames: Int) {
        var offset = 0
        var remaining = frames * CHANNELS
        var attempts = 0
        while (remaining > 0) {
            val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index < 0) {
                drain()
                if (++attempts > MAX_INPUT_ATTEMPTS) {
                    // Never block the capture thread indefinitely; losing audio beats freezing.
                    if (!dropped) DiagLog.log("AAC encoder is not accepting input; dropping audio")
                    dropped = true
                    return
                }
                continue
            }
            attempts = 0
            val input = codec.getInputBuffer(index) ?: continue
            input.clear()
            val shorts = input.order(ByteOrder.nativeOrder()).asShortBuffer()
            val n = minOf(remaining, shorts.remaining()) and 1.inv() // whole stereo frames
            shorts.put(pcm, offset, n)
            val ptsUs = framesIn * 1_000_000L / sampleRate
            codec.queueInputBuffer(index, 0, n * 2, ptsUs, 0)
            framesIn += n / CHANNELS
            offset += n
            remaining -= n
            drain()
        }
    }

    private fun drain() {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index < 0) {
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                return
            }
            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (!isConfig && info.size in 1..Adts.MAX_PAYLOAD) {
                val output = codec.getOutputBuffer(index)
                if (output != null) {
                    val frame = ByteArray(Adts.HEADER_SIZE + info.size)
                    Adts.writeHeader(frame, 0, sampleRate, CHANNELS, info.size)
                    output.position(info.offset)
                    output.limit(info.offset + info.size)
                    output.get(frame, Adts.HEADER_SIZE, info.size)
                    sink(frame)
                }
            }
            codec.releaseOutputBuffer(index, false)
        }
    }

    override fun close() {
        try {
            codec.stop()
        } catch (_: RuntimeException) {
        }
        codec.release()
    }

    companion object {
        const val MIME = "audio/mp4a-latm"
        private const val CHANNELS = 2
        private const val INPUT_TIMEOUT_US = 10_000L
        private const val MAX_INPUT_ATTEMPTS = 50
    }
}
