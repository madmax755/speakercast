package com.maxkendall.speakercast.stream

import com.maxkendall.speakercast.stream.StreamBuffer.ReadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class StreamBufferTest {
    private fun chunk(i: Int) = byteArrayOf(i.toByte())

    @Test
    fun readsChunksInOrder() {
        val buffer = StreamBuffer(4)
        buffer.put(chunk(1)); buffer.put(chunk(2))
        val a = buffer.read(0, 10) as ReadResult.Data
        assertEquals(1, a.chunk[0].toInt()); assertEquals(1L, a.nextCursor); assertEquals(0L, a.skipped)
        val b = buffer.read(a.nextCursor, 10) as ReadResult.Data
        assertEquals(2, b.chunk[0].toInt()); assertEquals(2L, b.nextCursor)
        assertSame(ReadResult.Timeout, buffer.read(b.nextCursor, 20))
        assertEquals(2L, buffer.head)
    }

    @Test
    fun slowReaderIsMovedForwardToOldestChunk() {
        val buffer = StreamBuffer(4)
        for (i in 0 until 10) buffer.put(chunk(i))
        val r = buffer.read(1, 10) as ReadResult.Data
        assertEquals(6, r.chunk[0].toInt()) // chunks 6..9 remain
        assertEquals(5L, r.skipped)
        assertEquals(7L, r.nextCursor)
    }

    @Test
    fun startCursorGivesPrebufferButNeverMoreThanAvailable() {
        val buffer = StreamBuffer(8)
        assertEquals(0L, buffer.startCursor(3))
        buffer.put(chunk(0)); buffer.put(chunk(1))
        assertEquals(0L, buffer.startCursor(3)) // only two chunks exist
        for (i in 2 until 20) buffer.put(chunk(i))
        assertEquals(17L, buffer.startCursor(3))
        assertEquals(20L, buffer.startCursor(0)) // live edge
        assertEquals(12L, buffer.startCursor(100)) // capped at ring capacity
        assertEquals(12, (buffer.read(buffer.startCursor(100), 10) as ReadResult.Data).chunk[0].toInt())
    }

    @Test
    fun blockedReaderWakesOnPut() {
        val buffer = StreamBuffer(4)
        val result = AtomicReference<ReadResult>()
        val done = CountDownLatch(1)
        Thread {
            result.set(buffer.read(0, 5000))
            done.countDown()
        }.start()
        Thread.sleep(50)
        buffer.put(chunk(42))
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertEquals(42, (result.get() as ReadResult.Data).chunk[0].toInt())
    }

    @Test
    fun closeReleasesReadersAndIgnoresFurtherWrites() {
        val buffer = StreamBuffer(4)
        val result = AtomicReference<ReadResult>()
        val done = CountDownLatch(1)
        Thread {
            result.set(buffer.read(0, 5000))
            done.countDown()
        }.start()
        Thread.sleep(50)
        buffer.close()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertSame(ReadResult.Closed, result.get())
        buffer.put(chunk(1))
        assertEquals(0L, buffer.head)
        assertSame(ReadResult.Closed, buffer.read(0, 10))
    }

    @Test
    fun concurrentWriterAndReadersSeeEveryChunkInOrder() {
        val buffer = StreamBuffer(256)
        val total = 2000
        val errors = AtomicReference<String>()
        val readers = (0 until 3).map {
            Thread {
                var cursor = 0L
                var expected = 0
                while (expected < total) {
                    when (val r = buffer.read(cursor, 2000)) {
                        is ReadResult.Data -> {
                            val value = ((r.chunk[0].toInt() and 0xFF) shl 8) or (r.chunk[1].toInt() and 0xFF)
                            if (r.skipped != 0L || value != expected) {
                                errors.set("expected $expected got $value skipped ${r.skipped}")
                                return@Thread
                            }
                            expected++
                            cursor = r.nextCursor
                        }
                        else -> {
                            errors.set("unexpected $r")
                            return@Thread
                        }
                    }
                }
            }.apply { start() }
        }
        for (i in 0 until total) {
            buffer.put(byteArrayOf((i shr 8).toByte(), i.toByte()))
            if (i % 50 == 0) Thread.sleep(1) // readers keep up with a 256-chunk ring
        }
        readers.forEach { it.join(5000) }
        assertEquals(null, errors.get())
    }
}
