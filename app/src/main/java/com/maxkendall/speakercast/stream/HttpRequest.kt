package com.maxkendall.speakercast.stream

import java.io.IOException
import java.io.InputStream

class HttpParseException(message: String) : IOException(message)

/** The request line and headers of an HTTP/1.x request (bodies are not supported or needed). */
data class HttpRequest(
    val method: String,
    val target: String,
    val version: String,
    /** Header names are lower-cased. */
    val headers: Map<String, String>,
) {
    /** Path without query string or fragment; absolute-form targets are reduced to their path. */
    val path: String
        get() {
            var t = target
            val scheme = t.indexOf("://")
            if (scheme in 1..7) {
                val slash = t.indexOf('/', scheme + 3)
                t = if (slash >= 0) t.substring(slash) else "/"
            }
            return t.substringBefore('?').substringBefore('#')
        }

    /** First byte position of a `Range: bytes=N-` header, or null if absent/unparseable. */
    val rangeStart: Long?
        get() {
            val value = headers["range"]?.trim() ?: return null
            if (!value.startsWith("bytes=", ignoreCase = true)) return null
            return value.substring(6).substringBefore(',').substringBefore('-').trim().toLongOrNull()
        }

    companion object {
        const val MAX_HEAD_BYTES = 8192

        /** Reads up to the blank line that ends the header block. Returns null on a clean EOF before any byte. */
        fun read(input: InputStream): HttpRequest? {
            val buf = ByteArray(MAX_HEAD_BYTES)
            var n = 0
            while (true) {
                val b = input.read()
                if (b < 0) {
                    if (n == 0) return null
                    throw HttpParseException("Connection closed mid-request")
                }
                if (n == buf.size) throw HttpParseException("Request head too large")
                buf[n++] = b.toByte()
                if (b == '\n'.code) {
                    if (n >= 4 && buf[n - 2] == '\r'.code.toByte() && buf[n - 3] == '\n'.code.toByte() &&
                        buf[n - 4] == '\r'.code.toByte()
                    ) break
                    if (n >= 2 && buf[n - 2] == '\n'.code.toByte()) break
                }
            }
            return parse(String(buf, 0, n, Charsets.ISO_8859_1))
        }

        fun parse(head: String): HttpRequest {
            val lines = head.split('\n').map { it.trimEnd('\r') }
            val requestLine = lines.firstOrNull { it.isNotBlank() } ?: throw HttpParseException("Empty request")
            val parts = requestLine.trim().split(' ').filter { it.isNotEmpty() }
            if (parts.size != 3) throw HttpParseException("Malformed request line")
            val (method, target, version) = parts
            if (!version.startsWith("HTTP/1.")) throw HttpParseException("Unsupported version $version")
            if (method.isEmpty() || !method.all { it in 'A'..'Z' || it == '-' }) {
                throw HttpParseException("Malformed method")
            }
            val headers = LinkedHashMap<String, String>()
            var seenRequestLine = false
            for (line in lines) {
                if (!seenRequestLine) {
                    if (line.isNotBlank()) seenRequestLine = true
                    continue
                }
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
            return HttpRequest(method, target, version, headers)
        }
    }
}
