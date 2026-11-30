package com.roonshield.roon

import com.roonshield.roon.model.Output
import com.roonshield.roon.model.Zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZoneTargetingTest {

    private fun zone(id: String, name: String, vararg outputs: String, state: String? = null) = Zone(
        zoneId = id,
        displayName = name,
        state = state,
        outputs = outputs.mapIndexed { i, o -> Output(outputId = "$id-o$i", displayName = o) },
    )

    private val system = zone("sys", "System Output", "System Output", state = "playing")
    private val kitchen = zone("kit", "Kitchen", "Kitchen")
    private val hegel = zone("heg", "Hegel H390", "Hegel H390")
    private val group = zone("grp", "Living Room + 1", "Living Room", "Hegel H390")

    @Test fun `hegel wins over system even when system is first and playing`() {
        assertEquals("heg", ZoneTargeting.pick(listOf(system, kitchen, hegel), null, null))
    }

    @Test fun `a group containing the hegel counts, whatever the group is named`() {
        assertEquals("grp", ZoneTargeting.pick(listOf(system, group), null, null))
    }

    @Test fun `hegel wins over a remembered zone on a fresh start`() {
        assertEquals("heg", ZoneTargeting.pick(listOf(kitchen, hegel), null, "kit"))
    }

    @Test fun `regrouping moves to the new hegel group, not system`() {
        assertEquals("grp", ZoneTargeting.pick(listOf(system, kitchen, group), "old-group-id", "old-group-id"))
    }

    @Test fun `a manual choice of another zone is kept while it exists`() {
        assertEquals("kit", ZoneTargeting.pick(listOf(system, kitchen, hegel), "kit", "kit"))
    }

    @Test fun `system is never picked, even if it was the current or only zone`() {
        assertEquals("heg", ZoneTargeting.pick(listOf(system, hegel), "sys", "sys"))
        assertEquals("kit", ZoneTargeting.pick(listOf(system, kitchen), "sys", "sys"))
        assertNull(ZoneTargeting.pick(listOf(system), "sys", "sys"))
    }

    @Test fun `system is not selectable`() {
        assertEquals(listOf("kit", "heg"), ZoneTargeting.selectable(listOf(system, kitchen, hegel)).map { it.zoneId })
    }
}
