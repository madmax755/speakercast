package com.maxkendall.speakercast.audio

object Wav {
    const val HEADER_SIZE = 44

    /**
     * Canonical 44-byte PCM WAV header. For a live stream the length is unknown, so by
     * default both size fields are set to the conventional "streaming" value 0xFFFFFFFF.
     */
    fun header(sampleRate: Int, channels: Int, bitsPerSample: Int, dataSize: Long = 0xFFFFFFFFL): ByteArray {
        val blockAlign = channels * bitsPerSample / 8
        val byteRate = sampleRate * blockAlign
        val riffSize = if (dataSize >= 0xFFFFFFFFL - 36) 0xFFFFFFFFL else dataSize + 36
        val out = ByteArray(HEADER_SIZE)
        ascii(out, 0, "RIFF")
        le32(out, 4, riffSize)
        ascii(out, 8, "WAVE")
        ascii(out, 12, "fmt ")
        le32(out, 16, 16)
        le16(out, 20, 1) // PCM
        le16(out, 22, channels)
        le32(out, 24, sampleRate.toLong())
        le32(out, 28, byteRate.toLong())
        le16(out, 32, blockAlign)
        le16(out, 34, bitsPerSample)
        ascii(out, 36, "data")
        le32(out, 40, dataSize)
        return out
    }

    /** Converts 16-bit samples to little-endian bytes. */
    fun pcmToBytes(pcm: ShortArray, offset: Int, count: Int): ByteArray {
        val out = ByteArray(count * 2)
        var p = 0
        for (i in offset until offset + count) {
            val s = pcm[i].toInt()
            out[p++] = s.toByte()
            out[p++] = (s shr 8).toByte()
        }
        return out
    }

    private fun ascii(out: ByteArray, at: Int, s: String) {
        for (i in s.indices) out[at + i] = s[i].code.toByte()
    }

    private fun le16(out: ByteArray, at: Int, v: Int) {
        out[at] = v.toByte()
        out[at + 1] = (v shr 8).toByte()
    }

    private fun le32(out: ByteArray, at: Int, v: Long) {
        out[at] = v.toByte()
        out[at + 1] = (v shr 8).toByte()
        out[at + 2] = (v shr 16).toByte()
        out[at + 3] = (v shr 24).toByte()
    }
}
