package com.maxkendall.speakercast.sonos

import com.maxkendall.speakercast.audio.StreamFormat

/** What we tell the speaker to play. */
data class CastUri(val uri: String, val metadata: String) {
    companion object {
        const val TITLE = "Speakercast (phone audio)"

        /**
         * - AAC goes through Sonos' internet-radio path (x-rincon-mp3radio://), which is built for
         *   endless MP3/AAC streams without a length.
         * - FLAC/WAV are handed over as a plain http:// resource with DLNA-style metadata naming
         *   the MIME type, the way UPnP bridges such as AirConnect do.
         */
        fun build(format: StreamFormat, host: String, port: Int, path: String): CastUri {
            val http = "http://$host:$port$path"
            return if (format.radioScheme) {
                CastUri("x-rincon-mp3radio://$host:$port$path", Didl.radio(TITLE))
            } else {
                CastUri(http, Didl.track(TITLE, http, format.mimeType))
            }
        }

        /** True if [currentUri] reported by the player is the stream identified by [token]. */
        fun isOurs(currentUri: String, token: String): Boolean = currentUri.contains("/$token/")
    }
}
