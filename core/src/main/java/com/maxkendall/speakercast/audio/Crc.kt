package com.maxkendall.speakercast.audio

/** The two CRCs used by FLAC framing. */
object Crc {
    private val crc8Table = IntArray(256) { i ->
        var c = i
        repeat(8) { c = if (c and 0x80 != 0) (c shl 1) xor 0x07 else c shl 1 }
        c and 0xFF
    }

    private val crc16Table = IntArray(256) { i ->
        var c = i shl 8
        repeat(8) { c = if (c and 0x8000 != 0) (c shl 1) xor 0x8005 else c shl 1 }
        c and 0xFFFF
    }

    /** CRC-8, polynomial x^8 + x^2 + x + 1, initial value 0. */
    fun crc8(data: ByteArray, offset: Int = 0, length: Int = data.size - offset, initial: Int = 0): Int {
        var crc = initial
        for (i in offset until offset + length) {
            crc = crc8Table[(crc xor data[i].toInt()) and 0xFF]
        }
        return crc
    }

    /** CRC-16, polynomial x^16 + x^15 + x^2 + 1 (0x8005), MSB first, initial value 0. */
    fun crc16(data: ByteArray, offset: Int = 0, length: Int = data.size - offset, initial: Int = 0): Int {
        var crc = initial
        for (i in offset until offset + length) {
            crc = ((crc shl 8) and 0xFFFF) xor crc16Table[((crc ushr 8) xor data[i].toInt()) and 0xFF]
        }
        return crc
    }
}
