package com.maxkendall.speakercast.audio

/** Wire formats Speakercast can serve. */
enum class StreamFormat(
    val id: String,
    val mimeType: String,
    val extension: String,
    /** True when Sonos should be handed an x-rincon-mp3radio:// URI (internet-radio code path). */
    val radioScheme: Boolean,
    val label: String,
) {
    FLAC("flac", "audio/flac", "flac", false, "FLAC lossless"),
    WAV("wav", "audio/wav", "wav", false, "WAV lossless"),
    AAC("aac", "audio/aac", "aac", true, "AAC 320 kbps");

    companion object {
        fun fromId(id: String?): StreamFormat? = entries.firstOrNull { it.id == id }
    }
}

/** What the user picks in the UI. */
enum class Quality { LOSSLESS, COMPATIBLE }

fun formatFor(quality: Quality, preferWav: Boolean): StreamFormat = when (quality) {
    Quality.LOSSLESS -> if (preferWav) StreamFormat.WAV else StreamFormat.FLAC
    Quality.COMPATIBLE -> StreamFormat.AAC
}

/**
 * Turns the format-neutral chunks held in the shared ring buffer into the exact bytes one
 * HTTP client receives. A new instance is created for every connection.
 */
interface ClientFramer {
    /** Bytes sent once, before the first chunk (container/stream header). */
    val prologue: ByteArray

    fun wrap(chunk: ByteArray): ByteArray
}

class FlacClientFramer(private val sampleRate: Int, blockSize: Int = FlacEncoder.DEFAULT_BLOCK_SIZE) : ClientFramer {
    private var frameNumber = 0L
    override val prologue: ByteArray =
        FlacFraming.streamHeader(sampleRate, FlacEncoder.CHANNELS, FlacEncoder.BITS, blockSize)

    override fun wrap(chunk: ByteArray): ByteArray {
        val frame = FlacFraming.frame(sampleRate, FlacEncoder.BITS, chunk, frameNumber)
        frameNumber = (frameNumber + 1) and 0x7FFFFFFFL
        return frame
    }
}

class WavClientFramer(sampleRate: Int) : ClientFramer {
    override val prologue: ByteArray = Wav.header(sampleRate, 2, 16)
    override fun wrap(chunk: ByteArray): ByteArray = chunk
}

/** ADTS frames are self-describing; nothing to add. */
class PassThroughFramer : ClientFramer {
    override val prologue: ByteArray = ByteArray(0)
    override fun wrap(chunk: ByteArray): ByteArray = chunk
}

fun StreamFormat.newFramer(sampleRate: Int): ClientFramer = when (this) {
    StreamFormat.FLAC -> FlacClientFramer(sampleRate)
    StreamFormat.WAV -> WavClientFramer(sampleRate)
    StreamFormat.AAC -> PassThroughFramer()
}
