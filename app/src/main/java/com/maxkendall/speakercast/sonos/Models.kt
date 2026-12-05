package com.maxkendall.speakercast.sonos

import java.net.URI

/** Fields of /xml/device_description.xml that we care about. */
data class DeviceInfo(
    /** "RINCON_..." without the "uuid:" prefix. */
    val uuid: String,
    val roomName: String,
    val modelName: String?,
    val friendlyName: String?,
)

object DeviceDescription {
    fun parse(xml: String): DeviceInfo? {
        val root = XmlUtil.parse(xml).documentElement
        val device = XmlUtil.descendants(root, "device").firstOrNull() ?: return null
        // Only look at the root device's direct children; embedded devices repeat these tags.
        val fields = XmlUtil.children(device).associate { XmlUtil.localName(it) to (it.textContent ?: "").trim() }
        val udn = fields["UDN"]?.removePrefix("uuid:")?.takeIf { it.isNotEmpty() } ?: return null
        val friendly = fields["friendlyName"]
        val room = fields["roomName"]?.takeIf { it.isNotEmpty() }
            ?: friendly?.takeIf { it.isNotEmpty() }
            ?: "Sonos"
        val model = (fields["displayName"]?.takeIf { it.isNotEmpty() } ?: fields["modelName"])
            ?.removePrefix("Sonos ")?.takeIf { it.isNotEmpty() }
        return DeviceInfo(udn, room, model, friendly)
    }
}

data class ZoneMember(
    val uuid: String,
    val roomName: String,
    val host: String?,
    /** Hidden players: the second speaker of a stereo pair, surrounds, subs. */
    val invisible: Boolean,
    /** Boost/Bridge devices that cannot play audio. */
    val isBridge: Boolean,
)

data class ZoneGroup(val id: String, val coordinatorUuid: String, val members: List<ZoneMember>) {
    val coordinator: ZoneMember? get() = members.firstOrNull { it.uuid == coordinatorUuid }
}

object ZoneGroupState {
    /** Parses the (already unescaped) ZoneGroupState document returned by GetZoneGroupState. */
    fun parse(xml: String): List<ZoneGroup> {
        if (xml.isBlank()) return emptyList()
        val root = XmlUtil.parse(xml).documentElement
        return XmlUtil.descendants(root, "ZoneGroup").mapNotNull { group ->
            val coordinator = group.getAttribute("Coordinator").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            // Direct children only: nested <Satellite> elements are bonded surrounds/subs.
            val members = XmlUtil.children(group).filter { XmlUtil.localName(it) == "ZoneGroupMember" }.map { m ->
                ZoneMember(
                    uuid = m.getAttribute("UUID"),
                    roomName = m.getAttribute("ZoneName").ifEmpty { "Sonos" },
                    host = hostOf(m.getAttribute("Location")),
                    invisible = m.getAttribute("Invisible") == "1",
                    isBridge = m.getAttribute("IsZoneBridge") == "1",
                )
            }
            ZoneGroup(group.getAttribute("ID"), coordinator, members)
        }
    }

    private fun hostOf(location: String): String? = try {
        URI(location).host
    } catch (_: Exception) {
        null
    }
}

/**
 * One selectable cast target: a Sonos group (very often a single room).
 * Transport commands always go to the group coordinator.
 */
data class Speaker(
    /** UUID of the group coordinator. */
    val id: String,
    /** Display name, e.g. "Living Room" or "Living Room + Kitchen". */
    val name: String,
    val coordinatorHost: String,
    /** UUIDs of all visible rooms in the group (coordinator first). */
    val memberIds: List<String>,
    val model: String? = null,
) {
    val isGroup: Boolean get() = memberIds.size > 1

    companion object {
        /** Converts topology into cast targets, sorted by name. Groups that cannot play, or whose
         * coordinator is not at a local network address, are dropped. */
        fun fromGroups(groups: List<ZoneGroup>, models: Map<String, String?> = emptyMap()): List<Speaker> =
            groups.mapNotNull { group ->
                val coordinator = group.coordinator ?: return@mapNotNull null
                val host = coordinator.host?.takeIf(LanAddress::isLocal) ?: return@mapNotNull null
                if (coordinator.isBridge) return@mapNotNull null
                val visible = group.members.filter { !it.invisible && !it.isBridge }
                if (visible.isEmpty()) return@mapNotNull null
                val ordered = visible.sortedWith(
                    compareBy<ZoneMember> { it.uuid != group.coordinatorUuid }.thenBy { it.roomName.lowercase() }
                )
                Speaker(
                    id = group.coordinatorUuid,
                    name = ordered.map { it.roomName }.distinct().joinToString(" + "),
                    coordinatorHost = host,
                    memberIds = ordered.map { it.uuid },
                    model = if (ordered.size == 1) models[group.coordinatorUuid] else null,
                )
            }.sortedBy { it.name.lowercase() }

        /** The target that currently contains the room [uuid] (groups change over time). */
        fun find(speakers: List<Speaker>, uuid: String?): Speaker? {
            if (uuid == null) return null
            return speakers.firstOrNull { it.id == uuid } ?: speakers.firstOrNull { uuid in it.memberIds }
        }
    }
}
