package com.maxkendall.speakercast.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream

class HttpRequestTest {
    private fun read(text: String) = HttpRequest.read(ByteArrayInputStream(text.toByteArray(Charsets.ISO_8859_1)))

    @Test
    fun parsesATypicalSonosRequest() {
        val request = read(
            "GET /abc123/stream.flac HTTP/1.1\r\n" +
                "CONNECTION: close\r\n" +
                "ACCEPT: */*\r\n" +
                "Host: 192.168.1.20:8090\r\n" +
                "USER-AGENT: Linux UPnP/1.0 Sonos/80.1-55014 (ZPS14)\r\n" +
                "icy-metadata:1\r\n" +
                "Range: bytes=0-\r\n" +
                "\r\n" +
                "ignored body"
        )!!
        assertEquals("GET", request.method)
        assertEquals("/abc123/stream.flac", request.path)
        assertEquals("HTTP/1.1", request.version)
        assertEquals("close", request.headers["connection"])
        assertEquals("Linux UPnP/1.0 Sonos/80.1-55014 (ZPS14)", request.headers["user-agent"])
        assertEquals("1", request.headers["icy-metadata"])
        assertEquals(0L, request.rangeStart)
    }

    @Test
    fun pathDropsQueryFragmentAndAbsoluteForm() {
        assertEquals("/a/b.aac", HttpRequest.parse("GET /a/b.aac?x=1&y=2#frag HTTP/1.0\r\n\r\n").path)
        assertEquals("/s/stream.wav", HttpRequest.parse("HEAD http://10.0.0.2:8090/s/stream.wav?z HTTP/1.1\r\n\r\n").path)
        assertEquals("/", HttpRequest.parse("GET http://10.0.0.2:8090 HTTP/1.1\r\n\r\n").path)
    }

    @Test
    fun rangeParsing() {
        fun range(value: String) = HttpRequest.parse("GET / HTTP/1.1\r\nRange: $value\r\n\r\n").rangeStart
        assertEquals(1000L, range("bytes=1000-"))
        assertEquals(5L, range("bytes=5-10, 20-30"))
        assertNull(range("bytes=-500"))
        assertNull(range("items=1-2"))
        assertNull(HttpRequest.parse("GET / HTTP/1.1\r\n\r\n").rangeStart)
    }

    @Test
    fun toleratesBareLineFeedsAndLeadingBlankLine() {
        val request = read("\r\nGET /x HTTP/1.1\nHost: a\nX-Empty:\n\n")!!
        assertEquals("/x", request.path)
        assertEquals("a", request.headers["host"])
        assertEquals("", request.headers["x-empty"])
    }

    @Test
    fun cleanEofBeforeAnyByteIsNotAnError() {
        assertNull(read(""))
    }

    @Test
    fun rejectsMalformedRequests() {
        assertThrows(HttpParseException::class.java) { read("GET /x HTTP/1.1\r\nHost: a\r\n") } // truncated
        assertThrows(HttpParseException::class.java) { HttpRequest.parse("GARBAGE\r\n\r\n") }
        assertThrows(HttpParseException::class.java) { HttpRequest.parse("GET /x HTTP/2\r\n\r\n") }
        assertThrows(HttpParseException::class.java) { HttpRequest.parse("get /x HTTP/1.1\r\n\r\n") }
        assertThrows(HttpParseException::class.java) { HttpRequest.parse("GET /x y HTTP/1.1\r\n\r\n") }
        assertThrows(HttpParseException::class.java) {
            read("GET /" + "a".repeat(HttpRequest.MAX_HEAD_BYTES) + " HTTP/1.1\r\n\r\n")
        }
    }
}
