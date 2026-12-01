package com.roonshield.roon

import com.roonshield.roon.model.Zone

/**
 * Decides which zone the app controls. Playback belongs on the Hegel (alone or grouped), and never
 * on the Core's "System Output".
 *
 * Matching is by name, not id: a grouped zone gets a fresh zone_id every time the group is formed,
 * so a remembered id goes stale and the old "first zone in the list" fallback landed on System.
 */
internal object ZoneTargeting {

    /** The Hegel on its own or any group that contains it. */
    fun isHegel(zone: Zone): Boolean =
        zone.displayName.mentions("hegel") || zone.outputs.any { it.displayName.mentions("hegel") }

    /** The Core's own audio device ("System Output"). Never a playback target. */
    fun isSystem(zone: Zone): Boolean =
        !isHegel(zone) && (zone.displayName.mentions("system") ||
            (zone.outputs.isNotEmpty() && zone.outputs.all { it.displayName.mentions("system") }))

    /** Zones the app may show and control. */
    fun selectable(zones: List<Zone>): List<Zone> = zones.filterNot(::isSystem)

    /**
     * The zone id to control. A still-valid current choice is kept; otherwise the Hegel wins, then
     * the last zone the user picked, then whatever is playing, then the first zone left.
     */
    fun pick(zones: List<Zone>, currentId: String?, preferredId: String?): String? {
        val allowed = selectable(zones)
        if (currentId != null && allowed.any { it.zoneId == currentId }) return currentId
        val target = allowed.firstOrNull(::isHegel)
            ?: allowed.firstOrNull { it.zoneId == preferredId }
            ?: allowed.firstOrNull { it.isPlaying }
            ?: allowed.firstOrNull()
        return target?.zoneId
    }

    private fun String?.mentions(word: String): Boolean = this?.contains(word, ignoreCase = true) == true
}
