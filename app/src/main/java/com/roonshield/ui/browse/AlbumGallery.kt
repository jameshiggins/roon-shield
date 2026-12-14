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
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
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

/** One picture in an album's gallery. */
internal sealed interface Shot {
    /** The whole disc. */
    data class Disc(val file: String) : Shot

    /** A record's label close up, as photographed. */
    data class Label(val file: String) : Shot

    /** A booklet page, an insert, an inner sleeve, a poster: any picture on file, shown as it is. */
    data class Page(val file: String) : Shot

    data object Back : Shot
}

/** Room kept under the picture for the arrow that says what ▼ does, and over it for ▲'s. */
private val GALLERY_ROOM = 30.dp
private val GALLERY_TOP = 26.dp

/** A hairline round a picture, so that a page as dark as the room it is shown in still has edges. */
private fun Modifier.pictureEdge() = border(1.dp, Color.White.copy(alpha = 0.14f))

/**
 * The selected record taken off the shelf and looked at: its front cover held up large ([lift]
 * going to 1), and from there ◀/▶ go round its pictures - front, disc, booklet pages and inserts,
 * back, and on round to the front again - one sliding in over the last. Leaving the front, the
 * cover slides off whichever way ▶ or ◀ pushed it ([coverSide]: -1 left, 1 right), leaving the
 * pictures ([deep] going to 1); coming back to it, it slides back in from that side.
 *
 * [level] is 1 at the front and 2 among the pictures; [at] the picture showing; [pictures] the
 * pictures read from file so far, by their place in [shots].
 */
@Composable
internal fun AlbumGallery(
    level: Int,
    lift: Animatable<Float, *>,
    deep: Animatable<Float, *>,
    coverSide: Float,
    current: Int,
    frontOf: (Int) -> ImageBitmap?,
    shots: List<Shot>,
    at: Int,
    back: ImageBitmap?,
    pictures: Map<Int, ImageBitmap>,
    card: Int,
    shelfSide: Dp,
    shelfCentre: Dp,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        val up = lift.value
        if (up <= 0f) return@BoxWithConstraints
        val inside = deep.value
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
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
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
                            Shot.Back -> if (back != null) Image(back, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxHeight().aspectRatio(1f).background(Color(card)).pictureEdge())
                            is Shot.Label -> pictures[i]?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxHeight().aspectRatio(1f).pictureEdge()) }
                            // As tall as the space allows, whatever size the scan is.
                            is Shot.Page -> pictures[i]?.let {
                                Box(modifier = Modifier.fillMaxHeight().widthIn(max = across), contentAlignment = Alignment.Center) {
                                    Image(
                                        it, contentDescription = null, contentScale = ContentScale.Fit,
                                        modifier = Modifier.aspectRatio(it.width.toFloat() / it.height.coerceAtLeast(1), matchHeightConstraintsFirst = true).pictureEdge(),
                                    )
                                }
                            }
                            null -> Unit
                        }
                    }
                }
            }
            // The front cover: what came up off the shelf. Going round to the pictures it slides
            // off the side it was pushed to, and comes back in from that side.
            if (inside < 1f) {
                Box(
                    modifier = Modifier
                        .size(side)
                        .graphicsLayer { translationX = coverSide * deep.value * awayPx }
                        .background(Color(card)),
                ) {
                    frontOf(current)?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                }
            }
        }

        // What the arrow keys do from here. The ones either side stand just clear of whatever
        // picture is showing, however wide it is; the one over it is the way back to the shelf. A hint, not furniture: on arriving at a picture they give a small bounce the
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
            // A ring with no ends: either way leads on, wherever there is anything besides the front.
            if (shots.isNotEmpty()) {
                Sideways(Icons.Rounded.ChevronLeft, -1f)
                Sideways(Icons.Rounded.ChevronRight, 1f)
            }
            // Under the large front cover, as under it on the shelf, what there is to see of this
            // record round the ring - its disc, its booklet, its back.
            if (level == 1) {
                Row(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = (GALLERY_ROOM - 17.dp) / 2),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    recordMarks(shots).forEach { (icon, what) -> Icon(icon, contentDescription = what, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(17.dp)) }
                }
            }
            // ▲ over the picture: back to the shelf.
            if (level >= 2) Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = null, tint = Color.White, modifier = Modifier.align(Alignment.TopCenter).offset(y = 1.dp).size(24.dp).graphicsLayer { alpha = 0.6f * hint.value; translationY = -0.4f * reach * nudge.value })
            // Where round the ring this is, the front counting as the first.
            if (shots.isNotEmpty()) {
                Text("${if (level == 1) 1 else at + 2} / ${shots.size + 1}", color = RoonTextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 6.dp).graphicsLayer { alpha = hint.value })
            }
        }
    }
}
