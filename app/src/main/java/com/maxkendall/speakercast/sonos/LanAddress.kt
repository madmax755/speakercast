package com.maxkendall.speakercast.sonos

/**
 * Speakercast only ever talks to speakers on the local network. This is the single definition
 * of "local": a literal IPv4 address in a private (RFC 1918) or link-local (RFC 3927) range.
 * Host names are rejected on purpose, so nothing is ever resolved through DNS.
 */
object LanAddress {
    private val IPV4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    /** Parses a dotted-quad IPv4 literal, or returns null. */
    fun parseIpv4(host: String): IntArray? {
        val match = IPV4.matchEntire(host) ?: return null
        val octets = IntArray(4) { match.groupValues[it + 1].toInt() }
        return octets.takeIf { o -> o.all { it in 0..255 } }
    }

    /** True for 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16 and 169.254.0.0/16. */
    fun isLocal(host: String?): Boolean {
        val o = parseIpv4(host ?: return false) ?: return false
        return when {
            o[0] == 10 -> true
            o[0] == 172 && o[1] in 16..31 -> true
            o[0] == 192 && o[1] == 168 -> true
            o[0] == 169 && o[1] == 254 -> true
            else -> false
        }
    }
}
