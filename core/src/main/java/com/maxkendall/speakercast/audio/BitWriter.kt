package com.maxkendall.speakercast.audio

/** MSB-first bit writer used by the FLAC encoder. */
class BitWriter(initialCapacity: Int = 16 * 1024) {
    private var buf = ByteArray(initialCapacity)
    private var pos = 0
    private var acc = 0L
    private var accBits = 0

    /** Total number of bits written so far. */
    val bitCount: Long get() = pos * 8L + accBits

    /** Writes the low [bits] bits of [value] (0..32), most significant first. */
    fun writeBits(value: Int, bits: Int) {
        if (bits == 0) return
        require(bits in 1..32) { "bits=$bits" }
        val mask = if (bits == 32) 0xFFFFFFFFL else (1L shl bits) - 1
        acc = (acc shl bits) or (value.toLong() and mask)
        accBits += bits
        while (accBits >= 8) {
            accBits -= 8
            if (pos == buf.size) buf = buf.copyOf(buf.size * 2)
            buf[pos++] = (acc ushr accBits).toByte()
        }
        acc = acc and ((1L shl accBits) - 1)
    }

    /** Writes [q] zero bits followed by a single one bit. */
    fun writeUnary(q: Int) {
        var left = q
        while (left >= 32) {
            writeBits(0, 32)
            left -= 32
        }
        writeBits(1, left + 1)
    }

    /** Pads with zero bits up to the next byte boundary. */
    fun alignToByte() {
        if (accBits != 0) writeBits(0, 8 - accBits)
    }

    fun reset() {
        pos = 0
        acc = 0
        accBits = 0
    }

    /** Returns the written bytes; the stream must be byte aligned. */
    fun toByteArray(): ByteArray {
        check(accBits == 0) { "not byte aligned" }
        return buf.copyOf(pos)
    }
}
