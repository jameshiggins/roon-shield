package com.roonshield.ui.browse

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where the records on a shelf stand, seen from above. A record is a plate hinged at its spine,
 * which faces the viewer; its sleeve runs straight back from there. [d] is how many records a
 * plate is from the selected one (negative to its left, fractional mid-flick).
 *
 * The records all stand square to the shelf, a good gap apart, and the viewer is close: so the
 * ones to the left show the backs of their sleeves and the ones to the right show the fronts. The
 * selected record is in the middle, pulled out and held up head-on (see [pull]), and the row parts
 * to make room for it. Flicking slides the whole row along.
 */
internal object ShelfGeometry {
    /** Gap from one record to the next, as a fraction of the sleeve's side. */
    const val PITCH = 0.36f

    /** Extra room either side of the selected record, as a fraction of the side: enough that its
     *  neighbours' sleeves, running back towards the middle, end where its own begins. */
    const val GAP = 0.6f

    /** Degrees a plate's sleeve swings from straight back: none, they all stand square. */
    @Suppress("UNUSED_PARAMETER")
    fun angle(d: Float): Float = 0f

    /** A plate's hinge, in the units of [side], measured from the middle of the view. */
    fun hinge(d: Float, side: Float): Float = (d * PITCH + d.coerceIn(-1f, 1f) * GAP) * side

    /** How far a plate is turned out of the row to be seen head-on, as a fraction of a quarter
     *  turn: 1 for the selected record, 0 for any a whole place or more away, easing between as
     *  the row slides. */
    fun pull(d: Float): Float {
        val t = (1f - abs(d)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * How squarely a plate at [hingeX] and [angleDegrees] faces a viewer [camera] in front of the
     * middle of the shelf: 0 edge-on, ±1 flat on. Positive when the viewer sees the side the
     * sleeve's right-hand neighbours stand against.
     *
     * Drawing plates from the most square to the most edge-on gets the overlaps right: each record
     * is hidden only by the ones nearer the middle of the view, which are the more edge-on.
     */
    fun facing(hingeX: Float, angleDegrees: Float, camera: Float): Float {
        val r = Math.toRadians(angleDegrees.toDouble())
        return ((sin(r) * camera - cos(r) * hingeX) / sqrt(hingeX * hingeX + camera * camera)).toFloat()
    }
}
