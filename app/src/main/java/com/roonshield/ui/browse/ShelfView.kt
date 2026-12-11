package com.roonshield.ui.browse

import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.layout.requiredSize
import com.roonshield.R
import androidx.compose.ui.res.painterResource
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.zIndex
import kotlin.math.ceil
import kotlin.math.floor
import com.roonshield.roon.LocalAlbums
import androidx.compose.material.icons.filled.FlipToBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import com.roonshield.ui.theme.RoonBackground
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roonshield.roon.model.BrowseItem
import com.roonshield.ui.components.AlbumArtCache
import com.roonshield.ui.components.LocalImmersive
import com.roonshield.ui.components.LocalNavRailFocus
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material.icons.automirrored.filled.MenuBook
import com.roonshield.ui.components.onFocusState
import com.roonshield.ui.theme.RoonAccent
import com.roonshield.ui.theme.RoonSurfaceVariant
import com.roonshield.ui.theme.RoonTextPrimary
import com.roonshield.ui.theme.RoonTextSecondary
import com.roonshield.wiki.BackCoverService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/** Viewer's distance from the shelf, in sleeve sides: nearer exaggerates the perspective. */
private const val CAMERA = 1.15f

/** A jump riffles only its last few records instead of every one in between. */
private const val RIFFLE = 4

/** The request PosterCard makes, so the shelf reuses whatever the grid already cached. */
private const val ART_SMALL = 320
private const val ART_LARGE = 640

/** Records either side of the selection whose art is kept loaded. */
private const val ART_WINDOW = 22

/** How long a record must stay selected before its write-up is looked up. */
private const val SETTLE_MS = 400L

private val SPINE = 24.dp
private val MAX_SIDE = 320.dp
private val CAPTION = 112.dp

/** Art asked for while a record is held up. */
private const val ART_HELD = 1200

/** A record's sleeve art and the colour its spine is printed in. */
private class ShelfArt(val bitmap: Bitmap, val spine: Int, val large: Boolean)

/**
 * A level shown as a shelf of records seen from close up: a row of sleeves standing square to the
 * shelf with gaps between, spines printed with artist and title. Those to the left show their
 * backs and those to the right their fronts, where a back cover is on file (see
 * [BackCoverService]; the front again otherwise). The selected record is in the middle, pulled
 * out of the row and held up head-on. ◀/▶ slide the row along (hold to riffle); OK opens
 * the selected record; ▼ takes it off the shelf to be looked at - its front large, then its
 * pictures, then its back (see [AlbumGallery]) - and ▲ (or Back) puts it back. Below the shelf: who it is, the release facts, and how its write-up opens.
 *
 * The whole shelf is one focus target and one drawing — the records are a picture of a position
 * ([index]), not separately focusable items.
 */
@Composable
internal fun ShelfView(
    items: List<BrowseItem>,
    index: MutableIntState,
    fetchArt: suspend (String, Int, Int) -> ByteArray?,
    firstFocus: FocusRequester,
    onOpen: (BrowseItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val last = items.lastIndex
    val current = index.intValue.coerceIn(0, last)

    // The shelf's position as a fraction: 3.4 is 40% of the way from record 3 to record 4. Read
    // only while drawing, so a flick animates without recomposing.
    val pos = remember { Animatable(current.toFloat()) }
    // With a record's cover held up, the row is a wheel with no ends, turned more slowly: whether
    // one is up, and the position to start a turn from when it goes round from the last record
    // to the first or back (NaN: an ordinary step).
    val upNow = remember { booleanArrayOf(false) }
    val wrapFrom = remember { floatArrayOf(Float.NaN) }
    val frontKey = items[current].ident()
    val shownKey = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(current) {
        val goal = current.toFloat()
        // The same record at a new position means the list changed under it (more of the level
        // loaded, a filter flipped): stay on it rather than riffle to where it now stands.
        val moved = frontKey != shownKey[0]
        shownKey[0] = frontKey
        if (!moved) { pos.snapTo(goal); return@LaunchedEffect }
        if (!wrapFrom[0].isNaN()) { pos.snapTo(wrapFrom[0]); wrapFrom[0] = Float.NaN }
        val gap = goal - pos.value
        if (abs(gap) > RIFFLE) pos.snapTo(goal - sign(gap) * RIFFLE)
        // (Held up, a cover has much further to travel on screen, and is run right to rest: a
        // spring is normally cut off a hundredth short of its goal and jumped the rest, which on
        // the wheel is a visible lurch at the end of every turn.)
        pos.animateTo(goal, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = if (upNow[0]) 70f else 260f, visibilityThreshold = 0.0001f))
    }

    var focused by remember { mutableStateOf(false) }
    // How far the selected record has been taken off the shelf (see AlbumGallery): 0 not at all,
    // 1 its front cover held up large, 2 its pictures, 3 its back.
    val level = remember { mutableIntStateOf(0) }
    val galleryAt = remember { mutableIntStateOf(0) }
    // For the key handler: how many pictures the gallery has, which it opens on, and whether
    // there is anything in it beyond the front and back, and a back at all.
    val gallerySize = remember { intArrayOf(1) }
    val galleryStart = remember { intArrayOf(0) }
    val hasGallery = remember { booleanArrayOf(false) }
    val hasBack = remember { booleanArrayOf(false) }
    val lift = remember { Animatable(0f) }
    val deep = remember { Animatable(0f) }
    val over = remember { Animatable(0f) }
    LaunchedEffect(level.intValue) {
        upNow[0] = level.intValue > 0
        when (level.intValue) {
            0 -> {
                // Back onto the shelf from wherever it had got to, righting itself as it goes.
                launch { over.animateTo(0f, tween(300)) }
                launch { deep.animateTo(0f, tween(300)) }
                lift.animateTo(0f, tween(440))
            }
            3 -> { launch { lift.animateTo(1f, tween(380)) }; over.animateTo(1f, tween(650)) }
            else -> {
                launch { lift.animateTo(1f, tween(380)) }
                if (over.value > 0f) over.animateTo(0f, tween(600))
                deep.animateTo(if (level.intValue == 2) 1f else 0f, tween(620))
            }
        }
    }
    BackHandler(enabled = level.intValue > 0) { level.intValue = 0 }
    // Held up, the record gets everything under the header: the write-up below the shelf is
    // covered and the scaffold puts the now-playing pill away.
    val immersive = LocalImmersive.current
    DisposableEffect(level.intValue > 0) {
        immersive?.value = level.intValue > 0
        onDispose { immersive?.value = false }
    }
    val leftExit = LocalNavRailFocus.current ?: FocusRequester.Default
    val context = LocalContext.current

    // Reads the position when the key arrives rather than the one composed with.
    fun flickKey(ev: KeyEvent): Boolean {
        val down = ev.type == KeyEventType.KeyDown
        val at = level.intValue
        // Past the front cover the record held is the one being looked at: ◀/▶ go through its
        // pictures (and do nothing at its back), ▼ goes to its back, ▲ comes back up a step.
        if (at >= 2) {
            when (ev.key) {
                Key.DirectionRight -> if (down && at == 2 && galleryAt.intValue < gallerySize[0] - 1) galleryAt.intValue++
                Key.DirectionLeft -> if (down && at == 2 && galleryAt.intValue > 0) galleryAt.intValue--
                Key.DirectionDown -> if (down && at == 2 && hasBack[0]) level.intValue = 3
                Key.DirectionUp -> if (down) {
                    if (at == 3 && hasGallery[0]) { galleryAt.intValue = galleryStart[0]; level.intValue = 2 } else level.intValue = 1
                }
                else -> return false
            }
            return true
        }
        val step = when (ev.key) {
            Key.DirectionRight -> 1
            Key.DirectionLeft -> -1
            // ▼ on the shelf holds the selected record's front up; ▼ again goes on to its
            // pictures, or straight to its back if a back is all there is.
            Key.DirectionDown -> {
                if (down) when {
                    at == 0 -> level.intValue = 1
                    hasGallery[0] -> { galleryAt.intValue = galleryStart[0]; level.intValue = 2 }
                    hasBack[0] -> level.intValue = 3
                }
                return true
            }
            Key.DirectionUp -> {
                if (at == 0) return false
                if (down) level.intValue = 0
                return true
            }
            else -> return false
        }
        var next = index.intValue.coerceIn(0, last) + step
        // With a cover held up the records go round: past the last is the first, and before the
        // first the last. The wheel turns the one notch either way.
        if (at == 1 && last > 0 && (next > last || next < 0)) {
            if (!down) return true
            next = if (next > last) 0 else last
            wrapFrom[0] = next - step.toFloat()
        }
        if (next > last) return true // nothing to the right of the shelf
        // ◀ on the first record leaves for the nav rail — but only on a fresh press, so riffling
        // back with the key held stops at the end of the shelf instead of sliding off it.
        if (next < 0) return ev.nativeKeyEvent.repeatCount > 0
        if (down) index.intValue = next
        return true
    }

    // Sleeve art for the records around the selection, by image key. Small for everything in
    // view, full-size for the one facing out.
    val art = remember { mutableStateMapOf<String, ShelfArt>() }
    LaunchedEffect(items, current) {
        val window = (current - ART_WINDOW).coerceAtLeast(0)..(current + ART_WINDOW).coerceAtMost(last)
        val wanted = window.mapNotNullTo(HashSet()) { items[it].imageKey?.takeIf(String::isNotEmpty) }
        art.keys.retainAll(wanted)
        // Nearest first, so the records in view fill in before the ones about to scroll on.
        for (k in window.sortedBy { abs(it - current) }) {
            val key = items[k].imageKey?.takeIf { it.isNotEmpty() } ?: continue
            if (art[key] != null) continue
            // Already in memory: on the shelf now, not a frame or two later.
            val ready = AlbumArtCache.peek(key, ART_SMALL, ART_SMALL)
            if (ready != null) art[key] = shelfArt(ready.asAndroidBitmap(), large = false)
            else launch {
                AlbumArtCache.get(key, ART_SMALL, ART_SMALL, fetchArt)?.let { if (art[key] == null) art[key] = shelfArt(it.asAndroidBitmap(), large = false) }
            }
        }
        val key = items[current].imageKey?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        if (art[key]?.large != true) {
            delay(150) // not for records merely riffled past
            AlbumArtCache.get(key, ART_LARGE, ART_LARGE, fetchArt)?.let { art[key] = shelfArt(it.asAndroidBitmap(), large = true) }
        }
    }

    val density = LocalDensity.current
    val painter = remember(density) { ShelfPainter(with(density) { 12.sp.toPx() }) }
    val labels = remember(items) { items.map { item -> listOfNotNull(item.subtitle?.takeIf { it.isNotBlank() }, item.title).joinToString("  •  ") } }

    // The write-up follows once the flicking stops, so riffling past forty records looks up one.
    val settled by produceState(current, current) { delay(SETTLE_MS); value = current }
    val subject = items[settled.coerceIn(0, last)]
    val about = rememberAbout(subject.title, subject.subtitle)
    // What is already known about the record in front shows at once, flicking or not; only a
    // lookup waits for the flicking to stop.
    val shownAbout = AboutStore.peek(items[current].title, items[current].subtitle) ?: about.takeIf { settled == current && !it.loading }
    // The records either side are looked up ahead of being reached, nearest first.
    LaunchedEffect(items, settled) {
        val around = (settled - 8).coerceAtLeast(0)..(settled + 8).coerceAtMost(last)
        for (k in around.sortedBy { abs(it - settled) }) runCatching { AboutStore.get(items[k].title, items[k].subtitle) }
    }

    // The backs of the sleeves around the selection, where one is on file, by item key. Looked up
    // one at a time (the lookup paces itself), nearest first, once the shelf has come to rest.
    val backs = remember { mutableStateMapOf<String, Bitmap>() }
    LaunchedEffect(items, settled) {
        if (BackCoverService.cacheDir == null) BackCoverService.cacheDir = File(context.cacheDir, "backcovers")
        val window = (settled - ART_WINDOW).coerceAtLeast(0)..(settled + ART_WINDOW).coerceAtMost(last)
        backs.keys.retainAll(window.mapTo(HashSet()) { items[it].ident() })
        for (k in window.sortedBy { abs(it - settled) }) {
            val item = items[k]
            val key = item.ident()
            val album = item.title?.takeIf { it.isNotBlank() } ?: continue
            if (backs[key] != null) continue
            val bytes = BackCoverService.backCover(album, item.subtitle) ?: continue
            withContext(Dispatchers.Default) { runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() }?.let { backs[key] = it }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
    val back = backs[items[current].ident()]
    val insideFiles = remember(items, current) { LocalAlbums.peek()?.insideFor(items[current]) ?: (null to null) }
    val pageFiles = remember(items, current) { LocalAlbums.peek()?.pagesFor(items[current]).orEmpty() }
    // The record's gallery: the disc first, if there is a picture of it; the front; the booklet's
    // pages and whatever else came inside (or the one picture from inside, failing pages); and
    // last the back. It opens on the disc, or failing that on the first thing after the front.
    val gallery = remember(items, current, back != null) {
        buildList {
            insideFiles.first?.let { add(Shot.Disc(it)) }
            add(Shot.Front)
            if (pageFiles.isNotEmpty()) pageFiles.forEach { add(Shot.Page(it)) } else insideFiles.second?.let { add(Shot.Page(it)) }
            if (back != null) add(Shot.Back)
        }
    }
    gallerySize[0] = gallery.size
    hasGallery[0] = gallery.any { it is Shot.Disc || it is Shot.Page }
    galleryStart[0] = if (gallery.first() is Shot.Disc) 0 else 1
    hasBack[0] = back != null
    val at = galleryAt.intValue.coerceIn(0, gallery.lastIndex)
    // The shelf keeps the size it has with the page as it normally is. Holding a record up puts
    // the now-playing pill away, which gives this view more height - and laid out to fill it,
    // every record on the shelf grew for a moment under the one being lifted.
    val restHeight = remember { mutableStateOf(maxHeight) }
    if (level.intValue == 0) restHeight.value = maxHeight
    Column(modifier = Modifier.fillMaxWidth().height(restHeight.value)) {
        Canvas(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .focusRequester(firstFocus)
                .focusProperties { left = leftExit }
                .onFocusState { focused = it }
                .onKeyEvent { flickKey(it) }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onOpen(items[index.intValue.coerceIn(0, last)]) }
                // Its own layer, so the ends of the shelf can fade out rather than stop dead.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        Brush.horizontalGradient(0f to Color.Transparent, 0.07f to Color.Black, 0.93f to Color.Black, 1f to Color.Transparent),
                        blendMode = BlendMode.DstIn,
                    )
                },
        ) {
            val side = minOf(size.height - 20.dp.toPx(), MAX_SIDE.toPx()).coerceAtLeast(96.dp.toPx())
            val spine = SPINE.toPx()
            val frame = ShelfFrame(
                cx = size.width / 2f,
                cy = size.height / 2f,
                side = side,
                spine = spine,
                camera = CAMERA * side,
                // A record standing well beyond the edge still shows: its sleeve runs back towards
                // the middle of the view.
                reach = size.width + side,
            )
            val p = pos.value
            val selected = index.intValue.coerceIn(0, last)
            val away = lift.value
            val plates = painter.plates
            plates.clear()
            fun stand(k: Int): Boolean {
                val d = k - p
                var x = ShelfGeometry.hinge(d, side)
                if (abs(x) > frame.reach) return false
                // As the selected record is lifted the rest of the row parts and runs off the
                // sides, leaving it the page.
                if (k != selected) x += (if (k < selected) -1f else 1f) * away * size.width
                val degrees = ShelfGeometry.angle(d)
                plates += Plate(k, x, degrees, ShelfGeometry.facing(x, degrees, frame.camera), ShelfGeometry.pull(d))
                return true
            }
            val middle = p.roundToInt().coerceIn(0, last)
            stand(middle)
            var k = middle + 1
            while (k <= last && stand(k)) k++
            k = middle - 1
            while (k >= 0 && stand(k)) k--
            // Squarest first (see ShelfGeometry.facing), then whatever is pulled out in front.
            plates.sortByDescending { if (it.pull > 0f) -it.pull else abs(it.facing) }

            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                // While the selected record is off the shelf it is not also standing on it: its
                // place in the row is empty until it is back. (Left there, its front showed
                // through behind the record coming down, which was still turning.)
                for (plate in plates) {
                    if (away > 0f && plate.index == selected) continue
                    val item = items[plate.index]
                    painter.plate(native, frame, plate, art[item.imageKey.orEmpty()], backs[item.ident()], labels[plate.index])
                }
            }
        }
        ShelfCaption(
            sleeve = null,
            item = items[current],
            hasDisc = insideFiles.first != null,
            hasBooklet = insideFiles.second != null,
            hasBack = back != null,
            about = shownAbout,
            modifier = Modifier.fillMaxWidth().height(CAPTION),
        )
    }
    val key = items[current].imageKey?.takeIf { it.isNotEmpty() }
    // Sharper art for the cover while it is held up - it is shown at more than twice the size -
    // and for the ones either side, so that the next is as sharp as it swings in on the wheel.
    // Each cover's own, by its own key.
    var sharpened by remember { mutableIntStateOf(0) }
    LaunchedEffect(items, current, level.intValue > 0) {
        if (level.intValue > 0) for (k in listOf(current, current + 1, current - 1, current + 2, current - 2)) {
            val wanted = items[Math.floorMod(k, last + 1)].imageKey?.takeIf { it.isNotEmpty() } ?: continue
            if (AlbumArtCache.peek(wanted, ART_HELD, ART_HELD) == null) {
                AlbumArtCache.get(wanted, ART_HELD, ART_HELD, fetchArt)
                sharpened++
            }
        }
    }
    val frontOf = { k: Int ->
        sharpened // read, so that a sharper picture arriving is drawn
        val wanted = items[k].imageKey.orEmpty()
        (if (wanted.isNotEmpty()) AlbumArtCache.peek(wanted, ART_HELD, ART_HELD) else null) ?: art[wanted]?.bitmap?.asImageBitmap()
    }
    // The pictures of the gallery that are files, read in as they are come to (and the ones
    // either side, so that the next is there to slide in), by their place in it. The first is
    // read as soon as the cover is up, to be there under it when it slides away.
    val pictures = remember(items[current].ident()) { mutableStateMapOf<Int, ImageBitmap>() }
    LaunchedEffect(items[current].ident(), at, level.intValue) {
        val around = when (level.intValue) { 0 -> emptyList(); 1 -> listOf(galleryStart[0]); else -> listOf(at, at + 1, at - 1) }
        for (i in around) {
            val file = when (val shot = gallery.getOrNull(i)) { is Shot.Disc -> shot.file; is Shot.Page -> shot.file; else -> null } ?: continue
            if (pictures[i] != null) continue
            val bytes = BackCoverService.picture(file)
            withContext(Dispatchers.Default) { bytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() } }?.let { pictures[i] = it.asImageBitmap() }
        }
    }
    val canvasHeight = restHeight.value - CAPTION
    AlbumGallery(
        level = level.intValue,
        lift = lift,
        deep = deep,
        over = over,
        pos = pos,
        current = current,
        last = last,
        frontOf = frontOf,
        shots = gallery,
        at = if (level.intValue == 1) galleryStart[0].coerceAtMost(gallery.lastIndex) else at,
        back = back?.asImageBitmap(),
        pictures = pictures,
        hasGallery = hasGallery[0],
        card = art[key.orEmpty()]?.spine ?: BLANK_SPINE,
        shelfSide = minOf(canvasHeight - 20.dp, MAX_SIDE).coerceAtLeast(96.dp),
        shelfCentre = canvasHeight / 2,
        modifier = Modifier.fillMaxSize(),
    )
    }
}

/** Under the shelf: the selected record's artist and title, then its place on the shelf with the
 *  release facts, then how the album's (failing that the artist's) write-up opens. */
@Composable
private fun ShelfCaption(sleeve: Bitmap?, item: BrowseItem, hasDisc: Boolean, hasBooklet: Boolean, hasBack: Boolean, about: About?, modifier: Modifier = Modifier) {
    val artist = item.subtitle?.takeIf { it.isNotBlank() }
    // Every line has its place whether or not its words have arrived, so the write-up coming in
    // moves nothing that is already on screen.
    Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.Top, modifier = modifier) {
    if (sleeve != null) {
        Image(sleeve.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(104.dp).border(1.dp, Color.White.copy(alpha = 0.14f)))
        Spacer(Modifier.width(18.dp))
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f, fill = false)) {
        // Marks for what ▼ will show of the record beyond its front: the disc, the booklet,
        // and - turned over - the back. They follow the album's name (the artist's, if that is
        // all there is), and come from what is on file, so they are there with the name.
        val marks = listOfNotNull(
            (Icons.Filled.Album to "Disc picture").takeIf { hasDisc },
            (Icons.AutoMirrored.Filled.MenuBook to "Booklet picture").takeIf { hasBooklet },
            (Icons.Filled.FlipToBack to "Back cover").takeIf { hasBack },
        )
        @Composable
        fun Marks() = marks.forEachIndexed { i, (icon, what) ->
            Spacer(Modifier.width(if (i == 0) 12.dp else 8.dp))
            Icon(icon, contentDescription = what, tint = RoonTextSecondary, modifier = Modifier.size(15.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(artist ?: item.title.orEmpty(), color = RoonTextPrimary, fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (artist == null) Marks()
        }
        if (artist != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.title.orEmpty(), color = RoonTextPrimary.copy(alpha = 0.78f), fontSize = 16.sp, lineHeight = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Marks()
            }
        }
        val facts = about?.facts?.rows.orEmpty().filterNot { it.first == "Producer" }.take(3).map { it.second }
        Spacer(Modifier.height(4.dp))
        Text(
            facts.joinToString("   ·   "),
            color = RoonTextSecondary, fontSize = 12.sp, lineHeight = 17.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        val blurb = about?.albumEntry?.extract ?: about?.artistEntry?.extract
        Spacer(Modifier.height(3.dp))
        Text(
            blurb?.substringBefore('\n').orEmpty(),
            color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp, lineHeight = 17.sp, textAlign = TextAlign.Center,
            minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 560.dp),
        )
    }
    }
}

/** The colour a sleeve's spine is printed in: the sleeve's own overall colour, kept dark enough
 *  for white lettering. */
private fun shelfArt(bitmap: Bitmap, large: Boolean): ShelfArt {
    val spine = runCatching {
        var r = 0; var g = 0; var b = 0
        val n = 8
        for (i in 0 until n) for (j in 0 until n) {
            val px = bitmap.getPixel((bitmap.width * (i + 0.5f) / n).toInt(), (bitmap.height * (j + 0.5f) / n).toInt())
            r += android.graphics.Color.red(px); g += android.graphics.Color.green(px); b += android.graphics.Color.blue(px)
        }
        val hsv = FloatArray(3)
        android.graphics.Color.RGBToHSV(r / (n * n), g / (n * n), b / (n * n), hsv)
        hsv[1] = hsv[1].coerceAtMost(0.8f)
        hsv[2] = hsv[2].coerceIn(0.2f, 0.5f)
        android.graphics.Color.HSVToColor(hsv)
    }.getOrDefault(BLANK_SPINE)
    return ShelfArt(bitmap, spine, large)
}

private const val BLANK_SPINE = 0xFF2C2D33.toInt()

/** The shelf as laid out for one frame, in pixels. */
private class ShelfFrame(val cx: Float, val cy: Float, val side: Float, val spine: Float, val camera: Float, val reach: Float) {
    /** Screen position of a point [x] along the shelf, [y] below its middle and [z] behind it. */
    fun sx(x: Float, z: Float) = cx + x * camera / (camera + z)
    fun sy(y: Float, z: Float) = cy + y * camera / (camera + z)
}

/** One record standing on the shelf: where its hinge is and how it is turned. */
private class Plate(val index: Int, val x: Float, val degrees: Float, val facing: Float, val pull: Float)

/** Draws plates. Holds the paints and scratch objects so a frame allocates next to nothing. */
private class ShelfPainter(textSize: Float) {
    val plates = ArrayList<Plate>()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        this.textSize = textSize
        typeface = Typeface.DEFAULT_BOLD
    }
    private val matrix = Matrix()
    private val path = Path()
    private val src = FloatArray(8)
    private val quad = FloatArray(8)
    private val fitted = HashMap<String, String>()
    private var fittedFor = 0f
    private val placeholder = RoonSurfaceVariant.toArgb()
    private val accent = RoonAccent.toArgb()

    // The box being drawn: where its middle is (along the shelf, and back from its front), and
    // the cosine and sine of how far it is turned.
    private var ox = 0f
    private var oz = 0f
    private var c = 1f
    private var s = 0f

    /**
     * A record is a box: two covers a spine's width apart, joined along the spine. In the row it
     * stands spine-out, its covers running straight back; pulled out, the same box is turned a
     * quarter turn about its upright axis so its front cover faces the viewer. Every stage between
     * is that one solid box part-turned and projected — nothing is morphed, swapped or faded — so
     * which cover shows, and when the spine comes round, is simply what the viewer could see.
     */
    fun plate(canvas: android.graphics.Canvas, f: ShelfFrame, plate: Plate, art: ShelfArt?, back: Bitmap?, label: String) {
        val turn = Math.toRadians(90.0 * plate.pull)
        c = cos(turn).toFloat()
        s = sin(turn).toFloat()
        val hw = f.spine / 2f
        val hs = f.side / 2f
        ox = plate.x
        // Kept just far enough back that its nearest corner is at the front of the shelf all the
        // way round, so the front cover, once square-on, is life size.
        oz = hw * s + hs * c
        val card = art?.spine ?: BLANK_SPINE

        // The front cover is the left-hand one in the row, the back cover the right-hand one:
        // records left of the viewer show their backs, records to the right their fronts.
        var lit = faceQuad(f, -hw, hs, -hw, -hs, -1f, 0f)
        if (lit >= 0f) cover(canvas, art?.bitmap, lit)
        lit = faceQuad(f, hw, -hs, hw, hs, 1f, 0f)
        if (lit >= 0f) cover(canvas, back ?: art?.bitmap, lit)

        // The open edge, opposite the spine: plain card.
        lit = faceQuad(f, hw, hs, -hw, hs, 0f, 1f)
        if (lit >= 0f) {
            tracePath()
            fill.color = card; fill.alpha = 255
            canvas.drawPath(path, fill)
            shade(canvas, lit)
            edge(canvas, 44)
        }

        // The spine, lettered top to bottom as it reads when the record stands upright.
        lit = faceQuad(f, -hw, -hs, hw, -hs, 0f, -1f)
        if (lit >= 0f) {
            tracePath()
            fill.color = card; fill.alpha = 255
            canvas.drawPath(path, fill)
            if (quad[2] - quad[0] > f.spine * 0.3f) {
                src[0] = 0f; src[1] = 0f
                src[2] = f.spine; src[3] = 0f
                src[4] = f.spine; src[5] = f.side
                src[6] = 0f; src[7] = f.side
                matrix.setPolyToPoly(src, 0, quad, 0, 4)
                val pad = f.spine * 0.5f
                canvas.save()
                canvas.concat(matrix)
                canvas.clipRect(0f, 0f, f.spine, f.side)
                canvas.translate(f.spine / 2f, pad)
                canvas.rotate(90f)
                text.alpha = 255
                canvas.drawText(fit(label, f.side - 2f * pad), 0f, -(text.ascent() + text.descent()) / 2f, text)
                canvas.restore()
            }
            shade(canvas, lit)
            edge(canvas, 44)
        }
    }

    /** One upright face of the box, between the corners ([u0], [v0]) and ([u1], [v1]) — across the
     *  box and back along it, from its middle — given left to right as seen from outside, with
     *  ([nu], [nv]) pointing out of it. Fills [quad] (top-left first, clockwise) and returns how
     *  squarely the face is turned to the viewer, 0..1; or -1 if it faces away and is not seen. */
    private fun faceQuad(f: ShelfFrame, u0: Float, v0: Float, u1: Float, v1: Float, nu: Float, nv: Float): Float {
        val x0 = ox + u0 * c - v0 * s; val z0 = oz + u0 * s + v0 * c
        val x1 = ox + u1 * c - v1 * s; val z1 = oz + u1 * s + v1 * c
        val nx = nu * c - nv * s; val nz = nu * s + nv * c
        // From the middle of the face to the viewer, who stands [ShelfFrame.camera] in front.
        val tx = -(x0 + x1) / 2f; val tz = -f.camera - (z0 + z1) / 2f
        val lit = (nx * tx + nz * tz) / sqrt(tx * tx + tz * tz)
        if (lit <= 0.002f) return -1f
        val half = f.side / 2f
        quad[0] = f.sx(x0, z0); quad[1] = f.sy(-half, z0)
        quad[2] = f.sx(x1, z1); quad[3] = f.sy(-half, z1)
        quad[4] = quad[2]; quad[5] = f.sy(half, z1)
        quad[6] = quad[0]; quad[7] = f.sy(half, z0)
        return lit
    }

    /** A cover, printed with [face] (blank card without), on the face now in [quad]. */
    private fun cover(canvas: android.graphics.Canvas, face: Bitmap?, lit: Float) {
        tracePath()
        fill.color = if (face == null) placeholder else BLANK_SPINE
        fill.alpha = 255
        canvas.drawPath(path, fill)
        if (face != null) {
            src[0] = 0f; src[1] = 0f
            src[2] = face.width.toFloat(); src[3] = 0f
            src[4] = src[2]; src[5] = face.height.toFloat()
            src[6] = 0f; src[7] = src[5]
            matrix.setPolyToPoly(src, 0, quad, 0, 4)
            canvas.drawBitmap(face, matrix, bitmapPaint)
        }
        shade(canvas, lit)
        edge(canvas, 36)
    }

    /** Lit from where the viewer stands: a face dims the further it is turned away. */
    private fun shade(canvas: android.graphics.Canvas, lit: Float) {
        fill.color = android.graphics.Color.BLACK
        fill.alpha = (255 * 0.45f * (1f - lit)).toInt().coerceIn(0, 255)
        canvas.drawPath(path, fill)
    }

    private fun tracePath() {
        path.rewind()
        path.moveTo(quad[0], quad[1])
        path.lineTo(quad[2], quad[3])
        path.lineTo(quad[4], quad[5])
        path.lineTo(quad[6], quad[7])
        path.close()
    }

    /** The cut edge of the card: what separates one dark sleeve from the next. */
    private fun edge(canvas: android.graphics.Canvas, alpha: Int) {
        stroke.color = android.graphics.Color.WHITE
        stroke.alpha = alpha
        stroke.strokeWidth = 1f
        canvas.drawPath(path, stroke)
    }

    private fun fit(label: String, room: Float): String {
        if (room != fittedFor) { fitted.clear(); fittedFor = room }
        return fitted.getOrPut(label) { TextUtils.ellipsize(label, text, room, TextUtils.TruncateAt.END).toString() }
    }
}
