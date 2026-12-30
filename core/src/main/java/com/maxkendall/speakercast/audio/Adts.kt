package com.maxkendall.speakercast.audio

/** ADTS framing for raw AAC access units (what MediaCodec's AAC encoder emits). */
object Adts {
    const val HEADER_SIZE = 7
    const val PROFILE_AAC_LC = 2
    const val MAX_PAYLOAD = 8191 - HEADER_SIZE

    private val sampleRates = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350
    )

    fun sampleRateIndex(sampleRate: Int): Int {
        val i = sampleRates.indexOf(sampleRate)
        require(i >= 0) { "Unsupported AAC sample rate $sampleRate" }
        return i
    }

    /** Writes a 7-byte ADTS header (MPEG-4, no CRC) into [out] at [offset]. */
    fun writeHeader(
        out: ByteArray,
        offset: Int,
        sampleRate: Int,
        channels: Int,
        payloadLength: Int,
        audioObjectType: Int = PROFILE_AAC_LC,
    ) {
        require(payloadLength in 0..MAX_PAYLOAD) { "AAC frame too large: $payloadLength" }
        require(channels in 1..7)
        val freq = sampleRateIndex(sampleRate)
        val frameLength = payloadLength + HEADER_SIZE
        out[offset] = 0xFF.toByte()
        out[offset + 1] = 0xF1.toByte() // sync, MPEG-4, layer 0, no CRC
        out[offset + 2] = (((audioObjectType - 1) shl 6) or (freq shl 2) or (channels shr 2)).toByte()
        out[offset + 3] = (((channels and 3) shl 6) or (frameLength shr 11)).toByte()
        out[offset + 4] = ((frameLength shr 3) and 0xFF).toByte()
        out[offset + 5] = (((frameLength and 7) shl 5) or 0x1F).toByte() // buffer fullness 0x7FF (VBR)
        out[offset + 6] = 0xFC.toByte() // one raw data block
    }

    fun header(sampleRate: Int, channels: Int, payloadLength: Int): ByteArray =
        ByteArray(HEADER_SIZE).also { writeHeader(it, 0, sampleRate, channels, payloadLength) }
}
