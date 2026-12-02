package com.roonshield.ui.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ShelfGeometryTest {

    private val side = 300f
    private val camera = 1.15f * side
    private fun facing(d: Float) = ShelfGeometry.facing(ShelfGeometry.hinge(d, side), ShelfGeometry.angle(d), camera)

    @Test
    fun recordsStandSquare_evenlySpacedBeyondTheSelection() {
        for (d in -20..20) assertEquals(0f, ShelfGeometry.angle(d.toFloat()), 0f)
        for (d in 1..20) {
            assertEquals(ShelfGeometry.PITCH * side, ShelfGeometry.hinge(d + 1f, side) - ShelfGeometry.hinge(d.toFloat(), side), 0.01f)
            assertEquals(-ShelfGeometry.hinge(d.toFloat(), side), ShelfGeometry.hinge(-d.toFloat(), side), 0.01f)
        }
    }

    @Test
    fun selectedRecordIsInTheMiddle_headOn_andOnlyIt() {
        assertEquals(0f, ShelfGeometry.hinge(0f, side), 0f)
        assertEquals(1f, ShelfGeometry.pull(0f), 0f)
        for (d in 1..10) {
            assertEquals(0f, ShelfGeometry.pull(d.toFloat()), 0f)
            assertEquals(0f, ShelfGeometry.pull(-d.toFloat()), 0f)
        }
        // Eases there and back as the row slides.
        var d = -1f
        while (d < 0f) { assertTrue(ShelfGeometry.pull(d + 0.05f) >= ShelfGeometry.pull(d)); d += 0.05f }
        assertEquals(ShelfGeometry.pull(0.3f), ShelfGeometry.pull(-0.3f), 0.0001f)
    }

    @Test
    fun rowPartsToClearTheHeadOnSleeve() {
        // A neighbour's sleeve runs back towards the middle; where it ends on screen is at or
        // beyond the edge of the selected sleeve, which is one side wide.
        val farEdge = ShelfGeometry.hinge(1f, side) * camera / (camera + side)
        assertTrue(farEdge >= side / 2f)
        // And the row keeps its order while it slides.
        var d = -6f
        while (d < 6f) { assertTrue(ShelfGeometry.hinge(d + 0.05f, side) > ShelfGeometry.hinge(d, side)); d += 0.05f }
    }

    @Test
    fun leftAndRightShowOppositeFaces() {
        for (d in -12..-1) assertTrue(facing(d.toFloat()) > 0f)
        for (d in 1..12) assertTrue(facing(d.toFloat()) < 0f)
    }

    @Test
    fun facing_ordersRecordsFromTheOutsideIn() {
        // Further from the middle is squarer to the viewer: drawn first, overlapped by the next in.
        for (d in 1..15) {
            assertTrue(abs(facing(d + 1f)) > abs(facing(d.toFloat())))
            assertTrue(abs(facing(-d - 1f)) > abs(facing(-d.toFloat())))
        }
    }
}
