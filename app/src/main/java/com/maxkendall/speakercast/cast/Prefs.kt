package com.maxkendall.speakercast.cast

import android.content.Context
import androidx.core.content.edit
import com.maxkendall.speakercast.audio.Quality
import com.maxkendall.speakercast.sonos.Speaker
import org.json.JSONArray
import org.json.JSONObject

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("speakercast", Context.MODE_PRIVATE)

    var selectedSpeakerId: String?
        get() = sp.getString("speaker_id", null)
        set(value) = sp.edit { putString("speaker_id", value) }

    var quality: Quality
        get() = if (sp.getString("quality", null) == "compatible") Quality.COMPATIBLE else Quality.LOSSLESS
        set(value) = sp.edit { putString("quality", if (value == Quality.COMPATIBLE) "compatible" else "lossless") }

    /** Advanced: serve Lossless as WAV instead of FLAC. */
    var preferWav: Boolean
        get() = sp.getBoolean("prefer_wav", false)
        set(value) = sp.edit { putBoolean("prefer_wav", value) }

    var askedNotificationPermission: Boolean
        get() = sp.getBoolean("asked_notifications", false)
        set(value) = sp.edit { putBoolean("asked_notifications", value) }

    /** The one-time in-app disclosure shown before the first capture consent. */
    var captureDisclosureShown: Boolean
        get() = sp.getBoolean("capture_disclosure_shown", false)
        set(value) = sp.edit { putBoolean("capture_disclosure_shown", value) }

    /** Speaker addresses the user typed in by hand. */
    var manualHosts: Set<String>
        get() = sp.getStringSet("manual_hosts", emptySet())?.toSet() ?: emptySet()
        set(value) = sp.edit { putStringSet("manual_hosts", value) }

    /** Last successful discovery, so the UI and the tile work instantly on the next launch. */
    var cachedSpeakers: List<Speaker>
        get() = try {
            val array = JSONArray(sp.getString("speakers", "[]"))
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                val members = o.getJSONArray("members")
                Speaker(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    coordinatorHost = o.getString("host"),
                    memberIds = (0 until members.length()).map(members::getString),
                    model = o.optString("model").takeIf { it.isNotEmpty() },
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
        set(value) {
            val array = JSONArray()
            for (s in value) {
                array.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("name", s.name)
                        .put("host", s.coordinatorHost)
                        .put("members", JSONArray(s.memberIds))
                        .put("model", s.model ?: "")
                )
            }
            sp.edit { putString("speakers", array.toString()) }
        }
}
