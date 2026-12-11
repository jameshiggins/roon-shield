package com.roonshield.ui.browse

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.FlipToBack
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roonshield.ui.theme.RoonBackground
import com.roonshield.ui.theme.RoonTextSecondary
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sin

/** One picture in an album's gallery. */
internal sealed interface Shot {
    /** The disc itself. */
    data class Disc(val file: String) : Shot

    /** A booklet page, an insert, an inner sleeve, a poster: any picture on file, shown as it is. */
    data class Page(val file: String) : Shot

    data object Back : Shot
}

/** Room kept under the picture for the arrow that says what ▼ does, and over it for ▲'s. */
private val GALLERY_ROOM = 30.dp
private val GALLERY_TOP = 26.dp

/** The wheel the covers ride on when ◀/▶ changes record with one held up: its radius in cover
 *  widths, and the degrees between one cover and the next - enough that a cover one notch round is
 *  off the screen altogether. */
private const val WHEEL_RADIUS = 2f
private const val WHEEL_NOTCH = 64f

/**
 * The selected record taken off the shelf and looked at, a step further with each ▼:
 *
 * 1. its front cover, large ([lift] going to 1). ◀/▶ here turn the wheel to the next record.
 * 2. its pictures ([deep] going to 1): the cover slides away off the disc, and ◀/▶ go through
 *    the gallery - disc, booklet pages and inserts, back - one sliding in over the last.
 * 3. its back ([over] going to 1): whatever is showing is turned over.
 *
 * [level] is which of those it is at; [at] the gallery picture showing; [pictures] the gallery
 * pictures read from file so far, by their place in [shots].
 */
@Composable
internal fun AlbumGallery(
    level: Int,
    lift: Animatable<Float, *>,
    deep: Animatable<Float, *>,
    over: Animatable<Float, *>,
    pos: Animatable<Float, *>,
    current: Int,
    last: Int,
    frontOf: (Int) -> ImageBitmap?,
    shots: List<Shot>,
    at: Int,
    back: ImageBitmap?,
    pictures: Map<Int, ImageBitmap>,
    card: Int,
    hasGallery: Boolean,
    shelfSide: Dp,
    shelfCentre: Dp,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        val up = lift.value
        if (up <= 0f) return@BoxWithConstraints
        val inside = deep.value
        val turned = over.value
        val room = maxHeight - GALLERY_ROOM - GALLERY_TOP
        val side = shelfSide + (room - shelfSide) * up
        val centre = shelfCentre + (GALLERY_TOP + room / 2 - shelfCentre) * up
        val across = maxWidth - 150.dp
        // (The dark comes up over the second half of the lift, once the row has had time to go.)
        Box(modifier = Modifier.matchParentSize().background(RoonBackground.copy(alpha = ((up - 0.45f) / 0.55f).coerceIn(0f, 1f))))

        val awayPx = with(LocalDensity.current) { (maxWidth / 2 + side / 2 + 8.dp).toPx() }
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = centre - side / 2)
                .height(side)
                .fillMaxWidth()
                // To the back: whatever is up is turned over, drawing back a little as it comes
                // round edge-on.
                .graphicsLayer {
                    rotationY = 180f * turned
                    cameraDistance = 16f * density
                    val scale = 1f - 0.14f * sin(Math.PI * turned).toFloat()
                    scaleX = scale
                    scaleY = scale
                },
            contentAlignment = Alignment.Center,
        ) {
            if (turned >= 0.5f) {
                // Turned back the right way round: the layer it sits in is seen from behind.
                Box(modifier = Modifier.fillMaxHeight().aspectRatio(1f).graphicsLayer { rotationY = 180f }.background(Color(card))) {
                    if (back != null) Image(back, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
                return@Box
            }
            // The pictures, under the cover until it has gone: they come up to size as it slides
            // off them, and a disc turns into place as a disc would.
            if (inside > 0f) {
                AnimatedContent(
                    targetState = at.coerceAtMost(shots.lastIndex).coerceAtLeast(0),
                    transitionSpec = {
                        val onward = targetState >= initialState
                        slideInHorizontally(tween(420)) { if (onward) it else -it } togetherWith slideOutHorizontally(tween(420)) { if (onward) -it else it }
                    },
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        val d = deep.value
                        val scale = 0.82f + 0.18f * d
                        scaleX = scale
                        scaleY = scale
                        if (shots.getOrNull(at) is Shot.Disc) rotationZ = -100f * (1f - d) * (1f - d)
                    },
                    label = "gallery",
                ) { i ->
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        when (val shot = shots.getOrNull(i)) {
                            is Shot.Disc -> pictures[i]?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxHeight().aspectRatio(1f)) }
                            Shot.Back -> if (back != null) Image(back, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxHeight().aspectRatio(1f).background(Color(card)))
                            // As tall as the space allows, whatever size the scan is.
                            is Shot.Page -> pictures[i]?.let {
                                Box(modifier = Modifier.fillMaxHeight().widthIn(max = across), contentAlignment = Alignment.Center) {
                                    Image(
                                        it, contentDescription = null, contentScale = ContentScale.Fit,
                                        modifier = Modifier.aspectRatio(it.width.toFloat() / it.height.coerceAtLeast(1), matchHeightConstraintsFirst = true),
                                    )
                                }
                            }
                            null -> Unit
                        }
                    }
                }
            }
            // The front cover: what came up off the shelf. ◀/▶ with it up turn the wheel the
            // covers ride on - flat to the viewer, its hub well below the screen - a notch, the
            // cover that was up swinging away round the rim and the next swinging up into its
            // place. ▼ slides it off to the left, leaving the pictures.
            if (inside < 1f) {
                val along = pos.value
                val turning = abs(along - current) > 0.0002f && inside == 0f
                val first = if (turning) floor(along).toInt() else current
                val lastShown = if (turning) ceil(along).toInt() else current
                for (k in first..lastShown) {
                    // (Round the ends: one before the first record is the last.)
                    val which = Math.floorMod(k, last + 1)
                    val d = if (turning) k - along else 0f
                    Box(
                        modifier = Modifier
                            .size(side)
                            .graphicsLayer {
                                translationX = -deep.value * awayPx
                                transformOrigin = TransformOrigin(0.5f, 0.5f + WHEEL_RADIUS)
                                rotationZ = d * WHEEL_NOTCH
                            }
                            .background(Color(card)),
                    ) {
                        frontOf(which)?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                    }
                }
            }
        }

        // What the arrow keys do from here. The ones either side stand just clear of whatever
        // picture is showing, however wide it is; the ones underneath say whether ▲ and ▼ lead
        // anywhere. A hint, not furniture: on arriving at a picture they give a small bounce the
        // way they point, and a couple of seconds later are gone.
        if (up > 0.9f && level > 0) {
            val hint = remember { Animatable(0f) }
            val nudge = remember { Animatable(0f) }
            LaunchedEffect(level, at, current) {
                nudge.snapTo(0f)
                hint.animateTo(1f, tween(180))
                repeat(2) {
                    nudge.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
                    nudge.animateTo(0f, spring(dampingRatio = 0.42f, stiffness = 220f))
                }
                delay(900)
                hint.animateTo(0f, tween(600))
            }
            val reach = with(LocalDensity.current) { 7.dp.toPx() }
            val shown = when {
                level != 2 -> side
                else -> (pictures[at]?.takeIf { shots.getOrNull(at) is Shot.Page }?.let { minOf(across, side * (it.width.toFloat() / it.height.coerceAtLeast(1))) }) ?: side
            }
            val out by animateDpAsState(shown / 2 + 28.dp, tween(300), label = "arrows")
            @Composable
            fun Sideways(icon: ImageVector, way: Float) {
                Icon(
                    icon, contentDescription = null, tint = Color.White,
                    modifier = Modifier.align(Alignment.TopCenter).offset(x = out * way, y = GALLERY_TOP + room / 2 - 17.dp).size(34.dp)
                        .graphicsLayer { alpha = 0.6f * hint.value; translationX = way * reach * nudge.value },
                )
            }
            val left = when (level) { 1 -> last > 0; 2 -> at > 0; else -> false }
            val right = when (level) { 1 -> last > 0; 2 -> at < shots.lastIndex; else -> false }
            if (left) Sideways(Icons.Rounded.ChevronLeft, -1f)
            if (right) Sideways(Icons.Rounded.ChevronRight, 1f)
            // Over the large front cover, what there is to see of this record further down - its
            // disc, its booklet, its back - shown and put away with the arrows.
            if (level == 1) {
                val marks = listOfNotNull(
                    Icons.Filled.Album.takeIf { shots.any { it is Shot.Disc } },
                    Icons.AutoMirrored.Filled.MenuBook.takeIf { shots.any { it is Shot.Page } },
                    Icons.Filled.FlipToBack.takeIf { back != null },
                )
                Row(
                    modifier = Modifier.align(Alignment.TopCenter).offset(y = 4.dp).graphicsLayer { alpha = 0.6f * hint.value },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    marks.forEach { Icon(it, contentDescription = null, tint = Color.White, modifier = Modifier.size(17.dp)) }
                }
            }
            // ▲ over the picture, ▼ under it.
            if (level >= 2) Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = null, tint = Color.White, modifier = Modifier.align(Alignment.TopCenter).offset(y = 1.dp).size(24.dp).graphicsLayer { alpha = 0.6f * hint.value; translationY = -0.4f * reach * nudge.value })
            val further = when (level) { 1 -> hasGallery || back != null; 2 -> back != null; else -> false }
            if (further) Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = Color.White, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(24.dp).graphicsLayer { alpha = 0.6f * hint.value; translationY = 0.4f * reach * nudge.value })
            if (level == 2 && shots.size > 1) {
                Text("${at + 1} / ${shots.size}", color = RoonTextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 6.dp).graphicsLayer { alpha = hint.value })
            }
        }
    }
}
