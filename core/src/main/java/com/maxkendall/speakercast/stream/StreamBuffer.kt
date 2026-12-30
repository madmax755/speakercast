package com.maxkendall.speakercast.stream

/**
 * Fixed-capacity ring of encoded chunks shared by one writer (the encoder) and any number
 * of readers (HTTP clients). Each reader keeps its own cursor (a chunk sequence number).
 *
 * Readers that fall more than [capacity] chunks behind are moved forward to the oldest
 * chunk still held - a live stream must never build up delay.
 */
class StreamBuffer(val capacity: Int) {
    private val lock = Object()
    private val ring = arrayOfNulls<ByteArray>(capacity)
    private var nextSeq = 0L
    private var closed = false

    sealed interface ReadResult {
        /** [skipped] chunks were dropped because the reader was too slow. */
        class Data(val chunk: ByteArray, val nextCursor: Long, val skipped: Long) : ReadResult
        data object Timeout : ReadResult
        data object Closed : ReadResult
    }

    init {
        require(capacity > 0)
    }

    /** Sequence number the next written chunk will get (== total chunks written). */
    val head: Long get() = synchronized(lock) { nextSeq }

    fun put(chunk: ByteArray) {
        synchronized(lock) {
            if (closed) return
            ring[(nextSeq % capacity).toInt()] = chunk
            nextSeq++
            lock.notifyAll()
        }
    }

    /**
     * Cursor for a newly connected reader: up to [backlog] chunks behind the live edge so the
     * player can fill its buffer quickly, but never older than what is still in the ring.
     */
    fun startCursor(backlog: Int): Long = synchronized(lock) {
        val oldest = maxOf(0L, nextSeq - capacity)
        maxOf(oldest, nextSeq - backlog.coerceAtLeast(0))
    }

    /** Blocks up to [timeoutMs] for the chunk at [cursor]. */
    fun read(cursor: Long, timeoutMs: Long): ReadResult {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        synchronized(lock) {
            while (true) {
                if (closed) return ReadResult.Closed
                if (cursor < nextSeq) {
                    val oldest = maxOf(0L, nextSeq - capacity)
                    val seq = maxOf(cursor, oldest)
                    val chunk = ring[(seq % capacity).toInt()]!!
                    return ReadResult.Data(chunk, seq + 1, seq - cursor)
                }
                val waitNs = deadline - System.nanoTime()
                if (waitNs <= 0) return ReadResult.Timeout
                lock.wait(waitNs / 1_000_000, (waitNs % 1_000_000).toInt())
            }
        }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
    }
}
