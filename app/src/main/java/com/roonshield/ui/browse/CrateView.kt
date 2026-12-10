package com.roonshield.ui.browse

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.roonshield.roon.model.BrowseItem
import com.roonshield.ui.components.AlbumArtCache
import com.roonshield.ui.components.LocalNavRailFocus
import com.roonshield.ui.components.onFocusState
import com.roonshield.ui.theme.RoonAccent
import com.roonshield.ui.theme.RoonSurface
import com.roonshield.ui.theme.RoonSurfaceVariant
import com.roonshield.ui.theme.RoonTextPrimary
import com.roonshield.ui.theme.RoonTextSecondary
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sign

/** Records standing in the stack behind the front one. */
private const val BEHIND = 10

/** Each record back sits this much closer to where the stack vanishes (perspective falloff). */
private const val RECEDE = 0.84f

/** How far the back of the stack rises above the front sleeve, and how much it narrows, as
 *  fractions of the sleeve's side. */
private const val LIFT = 0.13f
private const val SHRINK = 0.14f

/** A flicked record tips forward about its bottom edge, a little past flat, so it comes to rest
 *  face-up below the crate (and reads upside-down, as a record lying towards you does). */
private const val FALL_DEGREES = -100f

/** Room kept below the sleeve for that flat record, as a fraction of the sleeve's side. */
private const val FLAT_ROOM = 0.24f

/** Camera distance in sleeve heights: sets how much the falling record looms. */
private const val CAMERA = 5.7f

/** A jump (letter strip) riffles only its last few records instead of every one in between. */
private const val RIFFLE = 4

/** The request PosterCard makes, so slivers reuse whatever the grid already cached. */
private const val ART_SMALL = 320
private const val ART_LARGE = 640

/** How long a record must stay at the front before its write-up is looked up. */
private const val SETTLE_MS = 400L

private val TAB_RISE = 20.dp
private val TAB_SLOTS = floatArrayOf(0.05f, 0.41f, 0.77f)

/**
 * A level shown as a crate of records to flick through: one sleeve facing you, the rest standing
 * behind it with a divider tab at each new letter, and the record you just flicked past lying flat
 * in front. ◀/▶ flick (hold to riffle), OK opens the record, ▼ reaches the letter strip, where
 * ◀/▶ jump between dividers. Beside the crate: who it is, the release facts, and what the album
 * and its artist are about.
 *
 * The whole crate is one focus target — the records are a picture of a position ([index]), not
 * separately focusable items.
 */
@Composable
internal fun CrateView(
    items: List<BrowseItem>,
    sections: List<CrateSection>,
    index: MutableIntState,
    fetchArt: suspend (String, Int, Int) -> ByteArray?,
    firstFocus: FocusRequester,
    onOpen: (BrowseItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val last = items.lastIndex
    val current = index.intValue.coerceIn(0, last)

    // The crate's position as a fraction: 3.4 is record 3, 40% of the way down. Flicking retargets
    // the spring rather than queueing, so a held key riffles smoothly.
    val pos = remember { Animatable(current.toFloat()) }
    val frontKey = items[current].ident()
    val shownKey = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(current) {
        val goal = current.toFloat()
        // The same record at a new position means the list changed under it (more of the level
        // loaded, a filter flipped): stay on it rather than riffle to where it now stands.
        val moved = frontKey != shownKey[0]
        shownKey[0] = frontKey
        if (!moved) { pos.snapTo(goal); return@LaunchedEffect }
        val gap = goal - pos.value
        if (abs(gap) > RIFFLE) pos.snapTo(goal - sign(gap) * RIFFLE)
        pos.animateTo(goal, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 380f))
    }
    // Which records exist changes only as the position crosses a whole record; everything in
    // between is read in the draw phase, so a flick animates without recomposing.
    val base by remember(last) { derivedStateOf { floor(pos.value).toInt().coerceIn(0, last) } }

    var crateFocused by remember { mutableStateOf(false) }
    // Where ◀ goes once it is let through at the front of the crate (or the first letter).
    val leftExit = LocalNavRailFocus.current ?: FocusRequester.Default
    val sectionOrdinal = remember(sections) { sections.withIndex().associate { (i, s) -> s.start to i } }
    val activeSection = sections.indexOfLast { it.start <= current }

    // Reads the position when the key arrives rather than the one composed with: a handler that
    // closed over it would keep flicking from wherever the crate stood when it was installed.
    fun flickKey(ev: KeyEvent): Boolean {
        val step = when (ev.key) {
            Key.DirectionRight -> 1
            Key.DirectionLeft -> -1
            else -> return false
        }
        val next = index.intValue.coerceIn(0, last) + step
        if (next > last) return true // nothing to the right of a crate
        // ◀ on the first record leaves for the nav rail — but only on a fresh press, so riffling
        // back with the key held stops at the front of the crate instead of sliding out of it.
        if (next < 0) return ev.nativeKeyEvent.repeatCount > 0
        if (ev.type == KeyEventType.KeyDown) index.intValue = next
        return true
    }

    // The write-up follows once the flicking stops, so riffling past forty records looks up one.
    val settled by produceState(current, current) { delay(SETTLE_MS); value = current }
    val subject = items[settled.coerceIn(0, last)]
    val about = rememberAbout(subject.title, subject.subtitle)
    // What is already known about the record in front shows at once, flicking or not; only a
    // lookup waits for the flicking to stop.
    val shownAbout = AboutStore.peek(items[current].title, items[current].subtitle) ?: about.takeIf { settled == current && !it.loading }
    // The records either side are looked up ahead of being reached, nearest first.
    LaunchedEffect(items, settled) {
        val around = (settled - 5).coerceAtLeast(0)..(settled + 5).coerceAtMost(last)
        for (k in around.sortedBy { abs(it - settled) }) runCatching { AboutStore.get(items[k].title, items[k].subtitle) }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .focusRequester(firstFocus)
                .focusProperties { left = leftExit }
                .onFocusState { crateFocused = it }
                .onKeyEvent { flickKey(it) }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onOpen(items[current]) },
        ) {
            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                val side = minOf(maxWidth - 96.dp, (maxHeight - TAB_RISE) / (1f + LIFT + FLAT_ROOM)).coerceAtLeast(96.dp)
                // The sleeve sits low in its box: the stack and its tabs need the room above it,
                // the flat record less room below.
                val drop = (side * LIFT + TAB_RISE - side * FLAT_ROOM) / 2

                FlickHint(Icons.Filled.ChevronLeft, enabled = current > 0, focused = crateFocused, modifier = Modifier.offset(x = -(side / 2 + 30.dp), y = drop))
                FlickHint(Icons.Filled.ChevronRight, enabled = current < last, focused = crateFocused, modifier = Modifier.offset(x = side / 2 + 30.dp, y = drop))

                Box(modifier = Modifier.offset(y = drop).size(side)) {
                    for (k in (base - 1).coerceAtLeast(0)..(base + BEHIND + 1).coerceAtMost(last)) {
                        val item = items[k]
                        key(item.itemKey ?: "crate-$k") {
                            val depth = { k - pos.value }
                            Record(
                                imageKey = item.imageKey,
                                // Full-size art for the records about to be seen whole.
                                sharp = k <= base + 2,
                                fetchArt = fetchArt,
                                depth = depth,
                                modifier = Modifier
                                    .matchParentSize()
                                    // The stack draws back to front; flicked records lie over it.
                                    .zIndex(if (k <= base) 1000f + k else -k.toFloat())
                                    .graphicsLayer { placeRecord(depth()) },
                            )
                            val ordinal = sectionOrdinal[k]
                            if (ordinal != null && k > base) {
                                DividerTab(
                                    letter = sections[ordinal].letter,
                                    x = side * TAB_SLOTS[ordinal % TAB_SLOTS.size],
                                    width = side * 0.17f,
                                    modifier = Modifier
                                        .matchParentSize()
                                        // In front of its own record, behind the one before it.
                                        .zIndex(-k + 0.5f)
                                        .graphicsLayer {
                                            placeRecord(depth())
                                            // The divider goes down with the record in front of it.
                                            alpha = minOf(alpha, depth().coerceIn(0f, 1f))
                                        },
                                )
                            }
                        }
                    }
                }
            }
            CrateInfo(
                item = items[current],
                position = "${current + 1} / ${items.size}",
                about = shownAbout,
                modifier = Modifier.width(330.dp).fillMaxHeight().padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
            )
        }
        if (sections.size > 1) {
            LetterStrip(
                sections = sections,
                active = activeSection,
                onJump = { index.intValue = sections[it].start },
                onDone = { runCatching { firstFocus.requestFocus() } },
                leftExit = leftExit,
            )
        }
    }
}

/** Where a record at [depth] stands: positive depths recede into the stack behind the front
 *  sleeve, zero is the front, and 0..-1 is the fall forward onto the floor of the crate. */
private fun GraphicsLayerScope.placeRecord(depth: Float) {
    if (depth > 0f) {
        val far = 1f - RECEDE.pow(depth)
        transformOrigin = TransformOrigin(0.5f, 0f)
        scaleX = 1f - SHRINK * far
        scaleY = scaleX
        translationY = -LIFT * size.height * far
        alpha = (BEHIND + 1 - depth).coerceIn(0f, 1f) // the last record fades in as it joins the stack
    } else {
        transformOrigin = TransformOrigin(0.5f, 1f)
        rotationX = FALL_DEGREES * (-depth).coerceAtMost(1f)
        // In units of 72px; scaled to the sleeve so the perspective is the same at any size.
        cameraDistance = CAMERA * size.height / 72f
    }
}

@Composable
private fun Record(
    imageKey: String?,
    sharp: Boolean,
    fetchArt: suspend (String, Int, Int) -> ByteArray?,
    depth: () -> Float,
    modifier: Modifier = Modifier,
) {
    val key = imageKey?.takeIf { it.isNotEmpty() }
    val small by produceState(key?.let { AlbumArtCache.peek(it, ART_SMALL, ART_SMALL) }, key) {
        value = key?.let { AlbumArtCache.get(it, ART_SMALL, ART_SMALL, fetchArt) }
    }
    val large by produceState(if (sharp) key?.let { AlbumArtCache.peek(it, ART_LARGE, ART_LARGE) } else null, key, sharp) {
        if (key != null && sharp) AlbumArtCache.get(key, ART_LARGE, ART_LARGE, fetchArt)?.let { value = it }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .background(RoonSurfaceVariant)
            .drawWithContent {
                drawContent()
                // Shade by where the record is: deeper in the stack is darker, and a record dims
                // as it tips away from the light on its way down.
                val d = depth()
                val shade = if (d > 0f) (0.07f * d).coerceAtMost(0.6f) else 0.5f * (-d).coerceAtMost(1f)
                if (shade > 0f) drawRect(Color.Black, alpha = shade)
                // The cut edge of the card: what separates one dark sleeve from the next.
                drawLine(Color.White.copy(alpha = 0.22f), Offset(0f, 0.5f), Offset(size.width, 0.5f), strokeWidth = 1f)
            },
    ) {
        val art = large ?: small
        if (art != null) {
            Image(bitmap = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Filled.MusicNote, contentDescription = null, tint = RoonTextSecondary)
        }
    }
}

/** A letter divider's tab, standing up from the top edge of the first record filed behind it. */
@Composable
private fun DividerTab(letter: String, x: Dp, width: Dp, modifier: Modifier = Modifier) {
    Box(modifier = modifier) {
        Box(
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier
                .offset(x = x, y = -TAB_RISE)
                .size(width = width, height = TAB_RISE + 6.dp)
                .background(Color(0xFF2C2D33), RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp)),
        ) {
            Text(letter, color = RoonTextPrimary, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
private fun FlickHint(icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean, focused: Boolean, modifier: Modifier = Modifier) {
    Icon(
        icon,
        contentDescription = null,
        // The crate's focus cue: the arrows light up in the accent while ◀/▶ will flick it.
        tint = if (focused && enabled) RoonAccent else RoonTextPrimary.copy(alpha = if (!enabled) 0.10f else 0.30f),
        modifier = modifier.size(if (focused) 40.dp else 30.dp),
    )
}

/** Beside the crate: the front record's artist and title, its release facts, and the opening of
 *  the album's and the artist's articles. [about] is null while the crate is still being flicked. */
@Composable
private fun CrateInfo(item: BrowseItem, position: String, about: About?, modifier: Modifier = Modifier) {
    val artist = item.subtitle?.takeIf { it.isNotBlank() }
    Column(modifier = modifier) {
        Text(artist ?: item.title.orEmpty(), color = RoonTextPrimary, fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (artist != null) {
            Text(item.title.orEmpty(), color = RoonTextPrimary.copy(alpha = 0.78f), fontSize = 17.sp, lineHeight = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(4.dp))
        Text(position, color = RoonTextSecondary, fontSize = 12.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace)

        if (about == null) return@Column
        if (about.facts?.rows.orEmpty().isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            FactRows(about.facts, compact = true)
        }
        // The two openings share whatever height is left; each is cut to the lines that fit.
        val albumText = about.albumEntry?.extract
        val artistText = about.artistEntry?.extract
        if (albumText != null) {
            Spacer(Modifier.height(12.dp))
            Blurb("THE ALBUM", null, albumText, Modifier.weight(1.2f))
        } else if (artistText != null && !about.loading) {
            // Say so, rather than let the artist's story pass for the album's.
            Spacer(Modifier.height(12.dp))
            Text("No Wikipedia article for this album.", color = RoonTextSecondary, fontSize = 11.sp, lineHeight = 14.sp)
        }
        if (artistText != null) {
            Spacer(Modifier.height(10.dp))
            Blurb(about.artistName?.uppercase() ?: "THE ARTIST", about.artistEntry.description, artistText, Modifier.weight(1f))
        }
        if (albumText == null && artistText == null) {
            Spacer(Modifier.height(12.dp))
            Text(
                if (about.loading) "Looking it up…" else "No Wikipedia article found for this album or artist.",
                color = RoonTextSecondary, fontSize = 12.sp, lineHeight = 17.sp,
            )
        } else {
            Spacer(Modifier.height(6.dp))
            Text("From Wikipedia   ·   OK for tracks and the full story", color = RoonTextSecondary.copy(alpha = 0.8f), fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1)
        }
    }
}

@Composable
private fun Blurb(heading: String, tagline: String?, text: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Row {
            Text(heading, color = RoonAccent, fontSize = 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (tagline != null) {
                Text("   $tagline", color = RoonTextSecondary, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text.substringBefore('\n'),
            color = Color.White.copy(alpha = 0.84f), fontSize = 12.sp, lineHeight = 17.sp,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** The dividers in the crate, in order, with the current one marked. ◀/▶ jump between them. */
@Composable
private fun LetterStrip(sections: List<CrateSection>, active: Int, onJump: (Int) -> Unit, onDone: () -> Unit, leftExit: FocusRequester) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth().height(34.dp), contentAlignment = Alignment.Center) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(17.dp))
                .background(if (focused) RoonSurface else Color.Transparent)
                .focusProperties { left = leftExit }
                .onFocusState { focused = it }
                .onKeyEvent { ev ->
                    val to = when (ev.key) {
                        Key.DirectionRight -> active + 1
                        Key.DirectionLeft -> active - 1
                        else -> return@onKeyEvent false
                    }
                    if (to > sections.lastIndex) return@onKeyEvent true
                    if (to < 0) return@onKeyEvent ev.nativeKeyEvent.repeatCount > 0
                    if (ev.type == KeyEventType.KeyDown) onJump(to)
                    true
                }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDone)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            sections.forEachIndexed { i, section ->
                val here = i == active
                val color = if (!here) RoonTextSecondary else if (focused) RoonAccent else RoonTextPrimary
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(22.dp)) {
                    Text(section.letter, color = color, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = if (here) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                    Box(modifier = Modifier.padding(top = 2.dp).size(width = 12.dp, height = 2.dp).background(if (here) color else Color.Transparent))
                }
            }
        }
    }
}
