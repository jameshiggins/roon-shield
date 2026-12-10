package com.roonshield.ui.browse

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roonshield.ui.theme.RoonBackground
import com.roonshield.ui.theme.RoonTextSecondary

/** One picture in an album's gallery. */
internal sealed interface Shot {
    /** The disc itself. */
    data class Disc(val file: String) : Shot

    data object Front : Shot

    /** A booklet page, an insert, an inner sleeve: any picture on file, shown as it is. */
    data class Page(val file: String) : Shot

    data object Back : Shot
}

/** Room kept under the picture for the arrow that says ▲ goes back. */
private val GALLERY_ROOM = 30.dp

/**
 * An album's pictures, held up over the page: the selected record lifted off the shelf (as [lift]
 * goes to 1) and its gallery - the disc, the front, the booklet's pages, the back, each just the
 * picture there is of it - gone through with ◀/▶, one sliding in over the last. [at] is the picture showing;
 * [pictures] are the ones read from file so far, by their place in [shots].
 */
@Composable
internal fun AlbumGallery(
    lift: Animatable<Float, *>,
    shots: List<Shot>,
    at: Int,
    front: ImageBitmap?,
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
        val room = maxHeight - GALLERY_ROOM
        val side = shelfSide + (room - shelfSide) * up
        val centre = shelfCentre + (room / 2 - shelfCentre) * up
        val across = maxWidth - 170.dp
        // (The dark comes up over the second half of the lift, once the row has had time to go.)
        Box(modifier = Modifier.matchParentSize().background(RoonBackground.copy(alpha = ((up - 0.45f) / 0.55f).coerceIn(0f, 1f))))

        // On its way up or down the record is still the cover that stood on the shelf: whatever
        // picture the gallery is at comes in over that as it grows.
        if (up < 1f && shots.getOrNull(at) != Shot.Front && front != null) {
            Image(front, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.align(Alignment.TopCenter).offset(y = centre - side / 2).size(side).background(Color(card)))
        }
        AnimatedContent(
            targetState = at.coerceIn(0, shots.lastIndex),
            transitionSpec = {
                val onward = targetState >= initialState
                slideInHorizontally(tween(420)) { if (onward) it else -it } togetherWith slideOutHorizontally(tween(420)) { if (onward) -it else it }
            },
            modifier = Modifier.align(Alignment.TopCenter).offset(y = centre - side / 2).height(side).fillMaxWidth(),
            label = "gallery",
        ) { i ->
            val shot = shots.getOrNull(i)
            Box(
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (shot == Shot.Front) 1f else (lift.value / 0.6f).coerceIn(0f, 1f) },
                contentAlignment = Alignment.Center,
            ) {
                when (shot) {
                    is Shot.Disc -> pictures[i]?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxHeight().aspectRatio(1f)) }
                    Shot.Front -> if (front != null) Image(front, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxHeight().aspectRatio(1f).background(Color(card)))
                    Shot.Back -> if (back != null) Image(back, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxHeight().aspectRatio(1f).background(Color(card)))
                    // As tall as the space allows, whatever size the scan is: given only a
                    // height to fill, a small scan stayed its own width and was shown small.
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

        // What can be done from here: an arrow either side when there is a picture that way, and
        // a small one underneath for the way back up to the shelf.
        if (up > 0.9f) {
            @Composable
            fun Sideways(icon: ImageVector, at: Alignment, x: Dp) {
                Box(
                    modifier = Modifier.align(at).offset(x = x, y = room / 2 - 22.dp).size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, contentDescription = null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(30.dp)) }
            }
            if (at > 0) Sideways(Icons.Rounded.ChevronLeft, Alignment.TopStart, 16.dp)
            if (at < shots.lastIndex) Sideways(Icons.Rounded.ChevronRight, Alignment.TopEnd, (-16).dp)
            Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.align(Alignment.BottomCenter).size(26.dp))
            if (shots.size > 1) {
                Text("${at + 1} / ${shots.size}", color = RoonTextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 6.dp))
            }
        }
    }
}
