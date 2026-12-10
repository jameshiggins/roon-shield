package com.roonshield.ui.browse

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

/** The wheel the held-up sleeves ride on when ◀/▶ changes record: its radius in sleeve sides, and
 *  the degrees between one sleeve and the next - enough that a sleeve one notch round is off the
 *  screen altogether. */
private const val WHEEL_RADIUS = 2f
private const val WHEEL_NOTCH = 64f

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
 * the selected record; ▼ takes it off the shelf and holds it up large, ▼ again opens its case on
 * the disc and booklet (where there are pictures of them) and then turns it over to its back
 * (where there is one of that), and ▲ (or Back) undoes it. Below the shelf: who it is, the release facts, and how its write-up opens.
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
    val heldNow = remember { booleanArrayOf(false) }
    // A record changed with ◀/▶ while its back was showing goes off on the wheel as it was, back
    // out, and the next arrives front out: it is not first spun round to its front. [leaving] is
    // that record while it is on its way; [showingBack] and [snapShut] carry the news between the
    // key handler and the drawing.
    val leaving = remember { mutableStateOf<Int?>(null) }
    val showingBack = remember { booleanArrayOf(false) }
    val snapShut = remember { booleanArrayOf(false) }
    // ◀/▶ with the case open: the step to take once the case has been shut (0: none waiting).
    val shutThenStep = remember { mutableIntStateOf(0) }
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
        // (Run right to rest: a spring is normally cut off a hundredth short of its goal and
        // jumped the rest, which on the wheel is a visible lurch at the end of every turn.)
        // Held up large, a record has much further to travel on screen: the same spring would
        // whip it round and stop it dead, so it is given a slower, longer one.
        pos.animateTo(goal, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = if (heldNow[0]) 70f else 260f, visibilityThreshold = 0.0001f))
        leaving.value = null
    }

    var focused by remember { mutableStateOf(false) }
    // How far the selected record has been taken off the shelf: 0 not at all, then one step per
    // ▼ through what there is to see of it (see Stage) - its front held up large, its case open
    // on the disc and booklet if there are pictures of them, its back if there is one of that.
    val held = remember { mutableIntStateOf(0) }
    val stageCount = remember { mutableIntStateOf(1) }
    val lift = remember { Animatable(0f) }
    val open = remember { Animatable(0f) }
    // An open case shut the other way: the tray folded over onto the lid, which leaves it back out.
    val shut = remember { Animatable(0f) }
    // The booklet taken out of the open case and held up to read.
    val read = remember { Animatable(0f) }
    val turn = remember { Animatable(0f) }
    BackHandler(enabled = held.intValue > 0) { held.intValue = 0 }
    // Held up, the record gets everything under the header: the write-up below the shelf is
    // covered and the scaffold puts the now-playing pill away.
    val immersive = LocalImmersive.current
    DisposableEffect(held.intValue > 0) {
        immersive?.value = held.intValue > 0
        onDispose { immersive?.value = false }
    }
    val leftExit = LocalNavRailFocus.current ?: FocusRequester.Default

    // Reads the position when the key arrives rather than the one composed with.
    fun flickKey(ev: KeyEvent): Boolean {
        val step = when (ev.key) {
            Key.DirectionRight -> 1
            Key.DirectionLeft -> -1
            // ▼ takes the selected record off the shelf and on through what there is to see of
            // it; ▲ undoes each step. Past either end the key moves the focus as usual.
            Key.DirectionDown -> {
                // (Nothing below it to go on to: held up, the record has the page to itself.)
                if (held.intValue >= stageCount.intValue) return held.intValue > 0
                if (ev.type == KeyEventType.KeyDown) held.intValue++
                return true
            }
            Key.DirectionUp -> {
                if (held.intValue == 0) return false
                if (ev.type == KeyEventType.KeyDown) held.intValue--
                return true
            }
            else -> return false
        }
        val next = index.intValue.coerceIn(0, last) + step
        if (next > last) return true // nothing to the right of the shelf
        // ◀ on the first record leaves for the nav rail — but only on a fresh press, so riffling
        // back with the key held stops at the end of the shelf instead of sliding off it.
        if (next < 0) return ev.nativeKeyEvent.repeatCount > 0
        if (ev.type == KeyEventType.KeyDown) {
            // An open case is shut before the wheel turns, not whisked away open (or snapped
            // shut, which showed as a flash of the front).
            if (held.intValue > 1 && !showingBack[0]) {
                shutThenStep.intValue = step
                return true
            }
            index.intValue = next
            // The next record comes up front first, whichever side the last was showing.
            if (held.intValue > 1) {
                leaving.value = (next - step).takeIf { showingBack[0] }
                snapShut[0] = true
                held.intValue = 1
            }
        }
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
    val context = LocalContext.current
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
    val hasInside = insideFiles.first != null || insideFiles.second != null || pageFiles.isNotEmpty()
    // Front; the open case; the booklet a page at a time, and the open case again when it has
    // been read; the back.
    val stages = buildList {
        add(Stage.Front)
        if (hasInside) add(Stage.Inside)
        if (pageFiles.isNotEmpty()) { repeat(pageFiles.size) { add(Stage.Page) }; add(Stage.Inside) }
        if (back != null) add(Stage.Back)
    }
    stageCount.intValue = stages.size
    val stage = stages.getOrNull(held.intValue - 1) ?: stages.last().takeIf { held.intValue > 0 }
    showingBack[0] = stage == Stage.Back
    // (Front is step 1 and the open case step 2, so the first page is step 3.)
    val pageIndex = if (stage == Stage.Page) (held.intValue - 3).coerceIn(0, pageFiles.lastIndex) else -1
    LaunchedEffect(held.intValue > 0, stage) {
        // (A fold interrupted part-way counts as whichever end it was nearer.)
        if (shut.value > 0f) {
            if (shut.value > 0.5f) { turn.snapTo(1f); open.snapTo(0f) }
            shut.snapTo(0f)
        }
        if (held.intValue == 0) {
            // Back onto the shelf from wherever it had got to: it shuts and comes round to its
            // front as it goes down, and is square-on again a little before it lands - so the
            // one record is seen turning all the way into its place in the row.
            launch { read.animateTo(0f, tween(260)) }
            launch { open.animateTo(0f, tween(380)) }
            launch { turn.animateTo(0f, tween(470)) }
            lift.animateTo(0f, tween(540))
            return@LaunchedEffect
        }
        launch { lift.animateTo(1f, tween(360)) }
        if (snapShut[0]) {
            // Changed record: the new one is simply front out and shut, with nothing to undo.
            snapShut[0] = false
            turn.snapTo(0f)
            open.snapTo(0f)
        }
        if (stage == Stage.Page) {
            // The booklet comes out of the open case and up to be read.
            if (turn.value > 0f) turn.snapTo(0f)
            open.animateTo(1f, tween(300))
            read.animateTo(1f, tween(420))
            return@LaunchedEffect
        }
        if (read.value > 0f) read.animateTo(0f, tween(360))
        when {
            // From the open case to the back: the tray is folded over onto the lid, and the case
            // is shut with its back out. No shutting it front-out first and then turning it over.
            stage == Stage.Back && open.value > 0.5f -> {
                open.animateTo(1f, tween(200))
                shut.animateTo(1f, tween(750))
                turn.snapTo(1f); open.snapTo(0f); shut.snapTo(0f)
            }
            stage == Stage.Back -> {
                open.animateTo(0f, tween(300))
                turn.animateTo(1f, tween(700))
            }
            // And back again the same way: the tray folded out from over the lid.
            stage == Stage.Inside && turn.value > 0.5f -> {
                turn.animateTo(1f, tween(150))
                shut.snapTo(1f); open.snapTo(1f); turn.snapTo(0f)
                shut.animateTo(0f, tween(750))
            }
            else -> {
                if (turn.value > 0f) turn.animateTo(0f, tween(600))
                open.animateTo(if (stage == Stage.Inside) 1f else 0f, tween(650))
            }
        }
    }
    LaunchedEffect(shutThenStep.intValue) {
        val step = shutThenStep.intValue
        if (step != 0) {
            if (read.value > 0f) read.animateTo(0f, tween(260))
            open.animateTo(0f, tween(420))
            held.intValue = 1
            index.intValue = (index.intValue + step).coerceIn(0, last)
            shutThenStep.intValue = 0
        }
    }
    // The shelf keeps the size it has with the page as it normally is. Holding a record up puts
    // the now-playing pill away, which gives this view more height - and laid out to fill it,
    // every record on the shelf grew for a moment under the one being lifted.
    val restHeight = remember { mutableStateOf(maxHeight) }
    if (held.intValue == 0) restHeight.value = maxHeight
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
    // Sharper art for the record while it is held up: it is shown at more than twice the size.
    heldNow[0] = held.intValue > 0
    // Sharper art for the record while it is held up - it is shown at more than twice the size -
    // and for the ones either side, so that the next is as sharp as it swings in. Each sleeve's
    // own, by its own key: one image held over from the last record was what rode in on the wheel
    // as the next and then snapped to the right cover.
    var sharpened by remember { mutableIntStateOf(0) }
    LaunchedEffect(items, current, held.intValue > 0) {
        if (held.intValue > 0) for (k in listOf(current, current + 1, current - 1, current + 2, current - 2)) {
            val k2 = items.getOrNull(k)?.imageKey?.takeIf { it.isNotEmpty() } ?: continue
            if (AlbumArtCache.peek(k2, ART_HELD, ART_HELD) == null) {
                AlbumArtCache.get(k2, ART_HELD, ART_HELD, fetchArt)
                sharpened++
            }
        }
    }
    val frontOf = { k: Int ->
        sharpened // read, so that a sharper picture arriving is drawn
        val k2 = items[k].imageKey.orEmpty()
        (if (k2.isNotEmpty()) AlbumArtCache.peek(k2, ART_HELD, ART_HELD) else null) ?: art[k2]?.bitmap?.asImageBitmap()
    }
    // The disc and the booklet, read in once the record is off the shelf.
    val inside by produceState<Pair<ImageBitmap?, ImageBitmap?>>(null to null, items[current].ident(), held.intValue > 0 && hasInside) {
        value = null to null
        if (held.intValue > 0 && hasInside) {
            val (disc, booklet) = BackCoverService.inside(items[current].title.orEmpty(), items[current].subtitle)
            fun picture(bytes: ByteArray?) = bytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }?.asImageBitmap()
            value = withContext(Dispatchers.Default) { picture(disc) to picture(booklet) }
        }
    }
    // The page of the booklet being read, with its number (the last one stays up until the next
    // has been read in, so turning a page is never a blank).
    val page by produceState<Pair<Int, ImageBitmap?>>(-1 to null, items[current].ident(), pageIndex) {
        if (pageIndex >= 0) {
            val bytes = BackCoverService.picture(pageFiles[pageIndex])
            val picture = withContext(Dispatchers.Default) { bytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }?.asImageBitmap() }
            value = pageIndex to picture
        }
    }
    val canvasHeight = restHeight.value - CAPTION
    HeldSleeve(
        read = read,
        page = page,
        pageCount = pageFiles.size,
        pos = pos,
        current = current,
        last = last,
        frontOf = { k -> if (k == leaving.value) backs[items[k].ident()]?.asImageBitmap() ?: frontOf(k) else frontOf(k) },
        lift = lift,
        open = open,
        shut = shut,
        turn = turn,
        front = frontOf(current),
        back = back?.asImageBitmap(),
        disc = inside.first,
        booklet = inside.second,
        card = art[key.orEmpty()]?.spine ?: BLANK_SPINE,
        shelfSide = minOf(canvasHeight - 20.dp, MAX_SIDE).coerceAtLeast(96.dp),
        shelfCentre = canvasHeight / 2,
        // As big as the page under the header allows. Open, the case is two sleeves wide, and
        // has to fit that way too.
        heldSide = minOf(maxHeight, maxWidth - 64.dp),
        openSide = minOf(maxHeight, (maxWidth - 64.dp) / OPEN_WIDE),
        modifier = Modifier.fillMaxSize(),
    )
    }
}

/** What there is to see of a record taken off the shelf, in the order ▼ goes through it. */
private enum class Stage { Front, Inside, Page, Back }

// The open jewel case is a photograph of one (res/drawable-nodpi/jewel_tray.jpg: "CD Jewel Case
// (Front)" by DiscoA340, Wikimedia Commons, CC0), and these are where things are in it, the
// tray's height being 1. The tray half is wider than the cover by its hinge strip.
private const val TRAY_WIDE = 1.2f        // the photo's width
private const val TRAY_SHIFT = -0.059f    // how far its middle is from the cover's, so the well is under the cover
private const val HINGE_AT = -0.08f       // the hinge line, from the cover's left edge
private const val OPEN_WIDE = 2.2f        // the open case, lid and tray, across
private const val WELL_X = 0.548f         // the hub, across the photo and down it
private const val WELL_Y = 0.495f
private const val HUB_RADIUS = 0.078f

/** The hub of the tray, as an outline in the photo. */
private val HubShape = object : androidx.compose.ui.graphics.Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
        androidx.compose.ui.graphics.Outline.Generic(androidx.compose.ui.graphics.Path().apply {
            addOval(androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset(size.width * WELL_X, size.height * WELL_Y), size.height * HUB_RADIUS))
        })
}

/** Film grain: one tile of noise, laid over anything that is meant to be a snapshot. */
private val GRAIN: ImageBitmap by lazy {
    val n = 128
    val random = java.util.Random(7)
    val pixels = IntArray(n * n) { random.nextInt(256).let { android.graphics.Color.argb(255, it, it, it) } }
    Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** What a cheap 1990s compact camera did to a picture taken indoors: the flash burning out a
 *  patch off-centre, the light falling away to dark corners, a warm cast, and grain. */
@Composable
private fun SnapshotLook(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val flashAt = androidx.compose.ui.geometry.Offset(size.width * 0.4f, size.height * 0.34f)
        drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.05f), Color.Transparent), center = flashAt, radius = size.minDimension * 0.6f))
        drawRect(Brush.radialGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.55f), center = flashAt, radius = size.maxDimension * 0.85f))
        drawRect(Color(0x14FF9A3D))
        val grain = androidx.compose.ui.graphics.ShaderBrush(androidx.compose.ui.graphics.ImageShader(GRAIN, androidx.compose.ui.graphics.TileMode.Repeated, androidx.compose.ui.graphics.TileMode.Repeated))
        drawRect(grain, alpha = 0.11f, blendMode = BlendMode.Overlay)
    }
}

/** The selected record off the shelf: its sleeve growing from where it stood to nearly the height
 *  of the screen as [lift] goes to 1; its case opening like a book as [open] does, the lid
 *  swinging over to the left to show the booklet inside it and the disc in the tray; and, shut
 *  again, turning over to its back as [turn] goes to 1. The shelf behind goes dark meanwhile. */
@Composable
private fun HeldSleeve(
    read: Animatable<Float, *>,
    page: Pair<Int, ImageBitmap?>,
    pageCount: Int,
    pos: Animatable<Float, *>,
    current: Int,
    last: Int,
    frontOf: (Int) -> ImageBitmap?,
    lift: Animatable<Float, *>,
    open: Animatable<Float, *>,
    shut: Animatable<Float, *>,
    turn: Animatable<Float, *>,
    front: ImageBitmap?,
    back: ImageBitmap?,
    disc: ImageBitmap?,
    booklet: ImageBitmap?,
    card: Int,
    shelfSide: Dp,
    shelfCentre: Dp,
    heldSide: Dp,
    openSide: Dp,
    modifier: Modifier = Modifier,
) {
    val up = lift.value
    if (up <= 0f) return
    val apart = open.value
    val closing = shut.value
    val over = turn.value
    val large = heldSide + (openSide - heldSide) * apart * (1f - closing)
    val side = shelfSide + (large - shelfSide) * up
    val centre = shelfCentre + (heldSide / 2 - shelfCentre) * up
    // (The dark comes up over the second half of the lift, once the row has had time to go.)
    Box(modifier = modifier.background(RoonBackground.copy(alpha = ((up - 0.45f) / 0.55f).coerceIn(0f, 1f)))) {
        // ◀/▶ with a record held up: the sleeves ride on the rim of a great wheel, flat to the
        // viewer, whose hub is well below the screen. The wheel turns a notch: the record that was
        // up swings down and away round the rim, tilting as it goes, and the next swings up into
        // its place and comes upright.
        val at = pos.value
        if (abs(at - current) > 0.0002f) {
            for (k in floor(at).toInt()..ceil(at).toInt()) {
                if (k !in 0..last) continue
                val d = k - at
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = centre - side / 2)
                        .size(side)
                        .graphicsLayer {
                            // The hub: WHEEL_RADIUS sleeves below the sleeve's own middle.
                            transformOrigin = TransformOrigin(0.5f, 0.5f + WHEEL_RADIUS)
                            rotationZ = d * WHEEL_NOTCH
                        }
                        .background(Color(card)),
                ) {
                    frontOf(k)?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                }
            }
            return@Box
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                // Open, the tray is the right-hand half of the pair. Shut by folding the tray over
                // onto the lid, the case would end up a width to the left, so its hinge moves
                // right as it folds and the shut case lands in the middle.
                .offset(x = side * apart * (0.558f + 0.602f * closing), y = centre - side / 2)
                .size(side)
                .graphicsLayer {
                    rotationY = 180f * over
                    cameraDistance = 16f * density
                    // It draws back a little as it comes round edge-on.
                    val scale = 1f - 0.14f * sin(Math.PI * over).toFloat()
                    scaleX = scale
                    scaleY = scale
                },
        ) {
            if (over >= 0.5f) {
                // Turned back the right way round: the layer it sits in is seen from behind.
                Box(modifier = Modifier.fillMaxSize().graphicsLayer { rotationY = 180f }.background(Color(card)), contentAlignment = Alignment.Center) {
                    if (back != null) Image(back, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
                return@Box
            }
            // The lid: the front cover, hinged down its left edge, with the booklet behind it.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(1f)
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(HINGE_AT, 0.5f)
                        rotationY = -180f * apart
                        cameraDistance = 16f * density
                    }
                    .background(Color(card)),
            ) {
                if (apart < 0.5f) {
                    if (front != null) Image(front, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Box(modifier = Modifier.fillMaxSize().graphicsLayer { rotationY = 180f }) { CaseLid(booklet, front) }
                }
            }
            // The tray, with the disc in it: under the lid as that opens, and over it as the tray
            // itself is folded across to shut the case back-out.
            if (apart > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(if (closing > 0f) 2f else 0f)
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(HINGE_AT, 0.5f)
                            rotationY = -180f * closing
                            cameraDistance = 16f * density
                        },
                ) {
                    if (closing < 0.5f) CaseTray(disc)
                    else Box(modifier = Modifier.fillMaxSize().graphicsLayer { rotationY = 180f }.background(Color(card)), contentAlignment = Alignment.Center) {
                        if (back != null) Image(back, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
        // The booklet, out of the case and up to be read: it grows from where it lay in the
        // lid, a page (or a spread) filling the screen, and each ▼ slides the next one in.
        val reading = read.value
        if (reading > 0f) {
            Box(modifier = Modifier.matchParentSize().background(RoonBackground.copy(alpha = 0.93f * reading)))
            AnimatedContent(
                targetState = page,
                transitionSpec = {
                    val onward = targetState.first >= initialState.first
                    slideInHorizontally(tween(380)) { if (onward) it else -it } togetherWith slideOutHorizontally(tween(380)) { if (onward) -it else it }
                },
                modifier = Modifier.matchParentSize().graphicsLayer {
                    transformOrigin = TransformOrigin(0.27f, 0.5f)
                    scaleX = 0.4f + 0.6f * reading
                    scaleY = scaleX
                },
                label = "page",
            ) { (_, picture) ->
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (picture != null) Image(picture, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp))
                }
            }
            if (page.first >= 0 && reading > 0.9f) {
                Text("${page.first + 1} / $pageCount", color = RoonTextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp))
            }
        }
    }
}

private val CASE_PLASTIC = Color(0xFF1A1C22)
private val CASE_TRAY = Color(0xFF0A0B0D)

/** Light caught across a sheet of clear plastic. */
private val GLOSS = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.13f),
    0.32f to Color.White.copy(alpha = 0.03f),
    0.5f to Color.Transparent,
    1f to Color.Transparent,
)

/** The tray half of an open jewel case: a photograph of a real one, with the disc laid in the
 *  well and the photograph's own hub showing through the hole in the middle of it. */
@Composable
private fun CaseTray(disc: ImageBitmap?) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val s = maxHeight
        Box(modifier = Modifier.offset(x = s * TRAY_SHIFT).requiredSize(width = s * TRAY_WIDE, height = s)) {
            val photo = painterResource(R.drawable.jewel_tray)
            Image(photo, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            val across = s * 0.925f
            Box(
                modifier = Modifier
                    .offset(x = s * TRAY_WIDE * WELL_X - across / 2, y = s * WELL_Y - across / 2)
                    .size(across)
                    .shadow(s * 0.025f, CircleShape)
                    .clip(CircleShape)
                    .background(Color(0xFFB9BCC4)),
            ) {
                if (disc != null) Image(disc, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Image(photo, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize().clip(HubShape))
            SnapshotLook()
        }
    }
}

/** The inside of the lid: the booklet held behind clear plastic (the front cover, faintly, where
 *  there is no picture of the booklet). */
@Composable
private fun CaseLid(booklet: ImageBitmap?, front: ImageBitmap?) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(CASE_PLASTIC).border(1.dp, Color.White.copy(alpha = 0.14f))) {
        val w = maxWidth
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = w * 0.022f, top = w * 0.022f, end = w * 0.04f, bottom = w * 0.022f)
                .shadow(w * 0.008f)
                .background(Color(0xFFE9E6DF)),
        ) {
            if (booklet != null) Image(booklet, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            else if (front != null) Image(front, contentDescription = null, contentScale = ContentScale.Crop, alpha = 0.22f, modifier = Modifier.fillMaxSize())
        }
        // The tabs that hold the booklet in: two at the top, two at the bottom.
        for (x in listOf(0.2f, 0.72f)) for (top in listOf(true, false)) {
            Box(
                modifier = Modifier
                    .align(if (top) Alignment.TopStart else Alignment.BottomStart)
                    .offset(x = w * x)
                    .size(width = w * 0.08f, height = w * 0.03f)
                    .clip(if (top) RoundedCornerShape(bottomStart = w * 0.03f, bottomEnd = w * 0.03f) else RoundedCornerShape(topStart = w * 0.03f, topEnd = w * 0.03f))
                    .background(Color.White.copy(alpha = 0.16f)),
            )
        }
        Box(modifier = Modifier.fillMaxSize().background(GLOSS))
        SnapshotLook()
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
