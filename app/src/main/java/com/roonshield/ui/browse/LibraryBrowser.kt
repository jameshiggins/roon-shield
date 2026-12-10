package com.roonshield.ui.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed as listItemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roonshield.roon.ArtistCredits
import com.roonshield.roon.BrowseHeuristics
import com.roonshield.roon.BrowsePage
import com.roonshield.roon.BrowseSession
import com.roonshield.roon.LocalAlbums
import com.roonshield.roon.StreamingAlbums
import com.roonshield.roon.albumKey
import com.roonshield.roon.model.BrowseItem
import com.roonshield.roon.model.BrowseList
import kotlinx.coroutines.Job
import java.io.File
import com.roonshield.ui.RoonViewModel
import com.roonshield.ui.components.ActionSheet
import com.roonshield.ui.components.AlbumArt
import com.roonshield.ui.components.PosterCard
import com.roonshield.ui.components.RoonListItem
import com.roonshield.ui.components.SheetAction
import com.roonshield.ui.components.onFocusState
import com.roonshield.ui.theme.RoonAccent
import com.roonshield.ui.theme.RoonSurface
import com.roonshield.ui.theme.RoonTextPrimary
import com.roonshield.ui.theme.RoonTextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

enum class LibraryStyle(val label: String) {
    Grid("Grid"), Circle("Circle"), Tile("Tile"), List("List"), Crate("Crate"), Shelf("Shelf");

    /** Shown as a picture of a position to flick through, rather than a scrolling list. */
    val flicked get() = this == Crate || this == Shelf
}

/**
 * The one production browse surface for every Roon hierarchy. Owns an isolated browse session and:
 * a level stack (grid/list/detail with Back to go up), plus a native-style **action sheet** (Play
 * Now / Play Next / Add to Queue / Start Radio + "Add to Listen Later") shown when an item resolves
 * to an action list. Cursor bookkeeping keeps the visible level correct as the sheet opens/closes.
 */
@Composable
fun LibraryBrowser(
    viewModel: RoonViewModel,
    sessionKey: String,
    rootHierarchy: String,
    rootTitle: String,
    modifier: Modifier = Modifier,
    style: LibraryStyle = LibraryStyle.Grid,
    header: (@Composable () -> Unit)? = null,
    randomSample: Boolean = false,
    /** How many albums the random sample shows. */
    sampleSize: Int = 30,
    /** Fixed column count for the root grid (null = adaptive sizing). */
    rootColumns: Int? = null,
    /** Show a Local Library / Full Library toggle at the root (Albums tab). Local hides albums
     *  that came from a streaming service's library (Qobuz/TIDAL favorites). */
    libraryFilterChips: Boolean = false,
    /** Titles to auto-drill through from the hierarchy root before showing the first level —
     *  e.g. ["Library", "Tags", "Listen Later"] lands on the native Roon "Listen Later" tag. */
    rootPath: List<String> = emptyList(),
    /** Styles offered as a toggle at the root (none = no toggle). The caller owns the choice:
     *  [onStyle] is called with the one picked, to be passed back as [style]. */
    styleChoices: List<LibraryStyle> = emptyList(),
    onStyle: (LibraryStyle) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    // While music plays, only non-interrupting actions (Add Next / Queue) are offered.
    val activeZone by viewModel.activeZone.collectAsState()
    val playing = activeZone?.isPlaying == true
    // Re-pairing invalidates every server-side item key; keying the root load on the pairing epoch
    // reloads this level after a reconnect while the screen itself stays mounted.
    val pairingEpoch by viewModel.pairingEpoch.collectAsState()
    val session = remember(sessionKey) { viewModel.browseSession(sessionKey, rootHierarchy) }
    // The top level opens on what it showed last time (see LevelCache) and is read again behind
    // that; a sample that is only good for the day is stamped with the day.
    val cacheId = remember(sessionKey) { CACHE_VERSION + sessionKey + rootPath.joinToString("") { ">$it" } + if (randomSample) ">sample$sampleSize" else "" }
    val cacheStamp = if (randomSample) LocalDate.now().toEpochDay().toString() else ""
    val stack = remember(sessionKey) {
        val app = viewModel.getApplication<android.app.Application>()
        if (LevelCache.dir == null) LevelCache.dir = File(app.cacheDir, "levels")
        if (AboutStore.dir == null) AboutStore.dir = File(app.cacheDir, "about")
        if (LocalAlbums.file == null) LocalAlbums.file = app.getExternalFilesDir(null)?.let { File(it, "local-albums.json") }
        mutableStateListOf<BrowsePage>().apply {
            // (A filtered screen waits for its filter: see the load below.)
            if ((!libraryFilterChips || LocalAlbums.peek() != null || LevelCache.peekKeys(STREAMING_KEYS) != null) &&
                (!style.flicked || LevelCache.peekComplete(cacheId, cacheStamp))
            ) LevelCache.peek(cacheId, cacheStamp)?.let { add(rememberedPage(it)) }
        }
    }
    val sheetStack = remember(sessionKey) { mutableStateListOf<BrowsePage>() }
    var sheetAnchor by remember(sessionKey) { mutableStateOf<BrowseItem?>(null) }
    var loading by remember(sessionKey) { mutableStateOf(stack.isEmpty()) }
    // What "local" means: the albums the PC lists as files in the music folder, when it has sent
    // its list (see LocalAlbums); failing that, everything not in a streaming service's library.
    var localIndex by remember(sessionKey) { mutableStateOf(LocalAlbums.peek()) }
    var streamingKeys by remember(sessionKey) { mutableStateOf(LevelCache.peekKeys(STREAMING_KEYS) ?: emptySet()) }
    // The read of the live top level, while it is under way.
    val refreshing = remember(sessionKey) { arrayOfNulls<Job>(1) }
    var toast by remember(sessionKey) { mutableStateOf<String?>(null) }
    val firstFocus = remember(sessionKey) { FocusRequester() }

    // Auto-focus the first item of each level so the D-pad always has an anchor (unless a sheet is up).
    LaunchedEffect(stack.size, sheetStack.size, loading) {
        if (sheetStack.isEmpty() && !loading && stack.isNotEmpty()) runCatching { firstFocus.requestFocus() }
    }

    LaunchedEffect(sessionKey, pairingEpoch) {
        refreshing[0] = coroutineContext[Job]
        sheetStack.clear()
        val index = LocalAlbums.current()
        localIndex = index
        if (libraryFilterChips && index == null) LevelCache.keys(STREAMING_KEYS)?.let { streamingKeys = it }
        val remembered = LevelCache.level(cacheId, cacheStamp)
        // A filtered screen isn't shown from memory until its filter is known too: the level
        // appearing whole and then thinning out reads as the library being indexed again.
        // Nor is a crate or shelf, which shows a place in the level ("12 / 3001"), shown a level
        // that was only part read: it would open on one count and climb to another.
        val showRemembered = remembered != null &&
            (!libraryFilterChips || index != null || LevelCache.peekKeys(STREAMING_KEYS) != null) &&
            (!style.flicked || LevelCache.peekComplete(cacheId, cacheStamp))
        if (showRemembered && remembered != null) {
            if (stack.size != 1 || stack[0].items !== remembered) { stack.clear(); stack.add(rememberedPage(remembered)) }
            loading = false
        } else {
            stack.clear()
            loading = true
        }
        var home = session.home()
        for (title in rootPath) {
            val match = home.items.firstOrNull { it.title.equals(title, ignoreCase = true) }
                ?: home.items.firstOrNull { it.title?.contains(title, ignoreCase = true) == true }
            val key = match?.itemKey
            if (key == null) {
                home = BrowsePage(message = "\"$title\" not found in Roon. Create a \"$title\" tag in the Roon app (tag albums or artists), and it appears here.")
                break
            }
            home = session.open(key)
        }
        val fresh = when {
            randomSample -> buildRandomSample(session, home, index, if (index == null) viewModel.streamingAlbums() else null, sampleSize)
            // More was on show than a first read brings: read as far again before swapping it in,
            // so the level doesn't shrink and refill in front of the viewer.
            // A crate or shelf is read to the end before it is shown, for the same reason.
            style.flicked || (remembered != null && remembered.size > home.items.size) -> readThrough(session, home)
            else -> home
        }
        // The filter is settled before the level is shown, not a moment after it.
        if (libraryFilterChips && index == null) {
            val streaming = viewModel.streamingAlbums()
            if (streaming.complete) LevelCache.putKeys(STREAMING_KEYS, streaming.keys)
            if (streaming.complete || !showRemembered) streamingKeys = streaming.keys
        }
        // A read that came back empty (Core away) leaves what is remembered on show.
        if (fresh.items.isNotEmpty() || !showRemembered) {
            if (stack.size == 1) stack[0] = fresh else { stack.clear(); stack.add(fresh) }
        }
        loading = false
        if (fresh.items.isNotEmpty() && (randomSample || fresh.items.size >= fresh.totalCount)) {
            LevelCache.putLevel(cacheId, cacheStamp, fresh.items, if (randomSample) fresh.items.size else fresh.totalCount)
        }
    }
    LaunchedEffect(toast) { if (toast != null) { delay(2200); toast = null } }
    // Roon lists playlists without artwork — fill covers in from their tracks in the background.
    if (rootHierarchy == "playlists") {
        remember { PlaylistCovers.restore(viewModel) } // persisted covers show before any browsing
        val rootLoaded = stack.isNotEmpty()
        LaunchedEffect(pairingEpoch, rootLoaded) {
            if (rootLoaded) runCatching { PlaylistCovers.resolve(viewModel) }
        }
    }

    fun closeSheet() {
        scope.launch { repeat(sheetStack.size) { session.back() }; sheetStack.clear(); sheetAnchor = null }
    }
    fun open(item: BrowseItem) {
        scope.launch {
            loading = true
            // Something picked off a remembered level is found again on the live one, whose keys
            // are the ones the Core will answer to.
            refreshing[0]?.join()
            val live = stack.singleOrNull()?.items?.let { now ->
                if (now.any { it === item }) item else now.firstOrNull { it.ident() == item.ident() }
            } ?: item
            val k = live.itemKey
            if (k == null) { loading = false; return@launch }
            val page = session.open(k)
            if (BrowseHeuristics.isActionList(page.items)) { sheetAnchor = item; sheetStack.add(page) } else { stack.add(page) }
            loading = false
        }
    }
    fun pickAction(action: BrowseItem) {
        scope.launch {
            loading = true
            val res = session.open(action.itemKey ?: "")
            if (BrowseHeuristics.isActionList(res.items)) sheetStack.add(res) else { toast = action.title ?: "Done"; repeat(sheetStack.size) { session.back() }; sheetStack.clear(); sheetAnchor = null }
            loading = false
        }
    }
    fun back() {
        if (sheetStack.isNotEmpty()) {
            if (sheetStack.size > 1) { scope.launch { session.back() }; sheetStack.removeAt(sheetStack.lastIndex) } else closeSheet()
            return
        }
        if (stack.size > 1) scope.launch {
            val p = session.back()
            if (stack.size > 1) {
                stack.removeAt(stack.lastIndex)
                // Preserve a random-sampled root (don't overwrite it with the ordered parent).
                if (stack.size > 1 || !randomSample) stack[stack.lastIndex] = p
            }
        }
    }

    BackHandler(enabled = sheetStack.isNotEmpty() || stack.size > 1) { back() }

    val page = stack.lastOrNull()
    val atRoot = stack.size <= 1

    // Load-more paging: Roon lists can be thousands of items; we load a window and append on demand.
    // What has been read on belongs to the page it was read on from. When another takes that
    // page's place (the level remembered from last time, or read afresh after a reconnect) it is
    // not carried over: added to a page that already held the whole level, it doubled the count.
    val extra = remember(sessionKey) { mutableStateListOf<BrowseItem>() }
    var extraOf by remember(sessionKey) { mutableStateOf<BrowsePage?>(null) }
    var loadingMore by remember(sessionKey) { mutableStateOf(false) }
    var reachedEnd by remember(sessionKey) { mutableStateOf(false) }
    var sortMode by remember(sessionKey) { mutableStateOf(SortMode.Default) }
    var shuffleSeed by remember(sessionKey) { mutableStateOf(1) }
    var showSort by remember(sessionKey) { mutableStateOf(false) }
    LaunchedEffect(stack.size, sheetStack.size) {
        extra.clear(); loadingMore = false; reachedEnd = false; showSort = false
        sortMode = SortMode.Default
    }
    LaunchedEffect(page) {
        if (extraOf !== page) { extra.clear(); reachedEnd = false }
    }
    val baseItems = page?.items ?: emptyList()
    val items = if (extra.isEmpty() || extraOf !== page) baseItems else baseItems + extra
    val canLoadMore = page != null && !reachedEnd && items.size < page.totalCount
    fun loadMore() {
        val p = page ?: return
        if (loadingMore || reachedEnd || items.size >= p.totalCount) return
        loadingMore = true
        scope.launch {
            val more = runCatching { session.page(items.size, 100) }.getOrNull().orEmpty()
            // Drop any items we already have (guards against offset overlap -> duplicate keys / loops).
            val seen = HashSet<String>().apply { items.forEach { it.itemKey?.let(::add) } }
            val fresh = more.filter { it.itemKey == null || seen.add(it.itemKey) }
            // Only if the page read on from is still the one on show.
            if (stack.lastOrNull() === p) {
                if (extraOf !== p) { extra.clear(); extraOf = p }
                if (fresh.isEmpty()) reachedEnd = true else extra.addAll(fresh)
            }
            loadingMore = false
        }
    }
    var localOnly by remember(sessionKey) { mutableStateOf(true) }
    val excluded = if (libraryFilterChips && localOnly) streamingKeys else emptySet()
    // Remember the level as far as it has been read: the first read, or all of it once a crate or
    // a sort has read it through (never a part-scrolled grid over a complete one).
    LaunchedEffect(page, extra.size, canLoadMore) {
        if (atRoot && !randomSample && sheetStack.isEmpty() && items.isNotEmpty() && (extra.isEmpty() || !canLoadMore) &&
            items !== LevelCache.peek(cacheId) && items.size >= (LevelCache.peek(cacheId)?.size ?: 0).coerceAtMost(page?.totalCount ?: 0)
        ) LevelCache.putLevel(cacheId, cacheStamp, items.toList(), page?.totalCount ?: items.size)
    }
    // A sort must cover the whole level, so eagerly page through everything while a sort is active.
    LaunchedEffect(sortMode, canLoadMore, loadingMore) {
        if (sortMode != SortMode.Default && canLoadMore && !loadingMore) loadMore()
    }
    // A crate or shelf is filed (by artist unless a sort says otherwise) and flicked through by
    // position.
    val crate = atRoot && style.flicked
    val crateIndex = remember(sessionKey) { mutableIntStateOf(0) }
    LaunchedEffect(sortMode, shuffleSeed) { crateIndex.intValue = 0 }
    val sorted = if (crate) remember(items, sortMode, shuffleSeed) { crateOrder(items, sortMode, shuffleSeed) } else applySort(items, sortMode, shuffleSeed)
    val local = localIndex.takeIf { libraryFilterChips && localOnly }
    val displayItems = remember(sorted, excluded, atRoot, local) {
        when {
            !atRoot -> sorted
            local != null -> sorted.filter(local::isLocal)
            excluded.isNotEmpty() -> sorted.filter { albumKey(it) !in excluded }
            else -> sorted
        }
    }
    // The position follows its record when the list changes under it (more of the level loading
    // in and being filed, the library filter flipping) — except at the very front, which stays
    // the front.
    val anchor = remember(sessionKey) { CrateAnchor() }
    if (crate) {
        if (anchor.items !== displayItems) {
            val key = anchor.key
            val at = if (crateIndex.intValue > 0 && key != null) displayItems.indexOfFirst { it.ident() == key } else -1
            if (at >= 0) crateIndex.intValue = at
            anchor.items = displayItems
        }
        anchor.key = displayItems.getOrNull(crateIndex.intValue)?.ident()
    }
    val sorting = sortMode != SortMode.Default && canLoadMore // still loading the full set
    val showSentinel = canLoadMore && sortMode == SortMode.Default
    // A crate has no scroll position to trigger paging from, so it loads its level through.
    LaunchedEffect(crate, canLoadMore, loadingMore) {
        if (crate && canLoadMore && !loadingMore) loadMore()
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (atRoot) rootTitle else (page?.title?.ifEmpty { rootTitle } ?: rootTitle),
                    color = RoonTextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!atRoot) { Spacer(Modifier.width(12.dp)); Text("· Back goes up", color = RoonTextSecondary, fontSize = 12.sp) }
                if (loading || sorting) { Spacer(Modifier.width(12.dp)); CircularProgressIndicator(color = RoonAccent, modifier = Modifier.size(18.dp)) }
                Spacer(Modifier.weight(1f))
                if (libraryFilterChips && atRoot) {
                    ToggleChip("Local Library", selected = localOnly) { localOnly = true }
                    Spacer(Modifier.width(8.dp))
                    ToggleChip("Full Library", selected = !localOnly) { localOnly = false }
                    Spacer(Modifier.width(12.dp))
                }
                if (atRoot) {
                    styleChoices.forEachIndexed { i, choice ->
                        ToggleChip(choice.label, selected = style == choice) { onStyle(choice) }
                        Spacer(Modifier.width(if (i == styleChoices.lastIndex) 12.dp else 8.dp))
                    }
                }
                if (atRoot || items.isNotEmpty()) SortChip(sortMode) { if (items.isNotEmpty()) showSort = true }
            }
            Spacer(Modifier.height(12.dp))

            if (items.isEmpty() && !loading) {
                Text(page?.message ?: "Nothing here.", color = RoonTextSecondary, fontSize = 14.sp)
            } else if (!atRoot && !BrowseHeuristics.looksLikeGrid(items)) {
                // An album's or artist's page carries its write-up alongside: ▶ from the tracks reads it.
                val subject = remember(page) { aboutSubject(page, items) }
                Row(modifier = Modifier.fillMaxSize()) {
                    DetailView(page, displayItems, viewModel, firstFocus, showSentinel, playing, ::loadMore, ::open, Modifier.weight(1f))
                    if (subject != null) {
                        Spacer(Modifier.width(16.dp))
                        AboutPane(rememberAbout(subject.album, subject.artistLine, subject.knownAlbum), modifier = Modifier.width(290.dp))
                    }
                }
            } else if (crate && style == LibraryStyle.Shelf) {
                ShelfView(displayItems, crateIndex, viewModel::loadArt, firstFocus, ::open)
            } else if (crate) {
                val sections = remember(displayItems, sortMode) { crateSections(displayItems, sortMode) }
                CrateView(displayItems, sections, crateIndex, viewModel::loadArt, firstFocus, ::open)
            } else {
                GridView(displayItems, if (atRoot) style else LibraryStyle.Grid, viewModel, if (atRoot) header else null, firstFocus, showSentinel, if (atRoot) rootColumns else null, ::loadMore, ::open)
            }
        }

        if (sheetStack.isNotEmpty()) {
            // While playing, offer only Add Next / Queue so a stray click can't cut the music.
            // (If Roon offers no queue-safe action here — e.g. a radio stream — show the full set.)
            val rawActions = sheetStack.last().items
            val ordered = rawActions.filterNot(::isPlayNow) + rawActions.filter(::isPlayNow)
            val sheetActions = if (playing) ordered.filter(::isQueueSafe).ifEmpty { ordered } else ordered
            ActionSheet(
                heading = sheetAnchor?.title,
                subheading = sheetAnchor?.subtitle,
                imageKey = sheetAnchor?.imageKey,
                fetchArt = viewModel::loadArt,
                actions = sheetActions,
                extraActions = emptyList(),
                onPick = ::pickAction,
                onExtra = {},
                onDismiss = ::closeSheet,
            )
        }
        if (showSort) {
            ActionSheet(
                heading = "Sort",
                subheading = null,
                imageKey = null,
                fetchArt = viewModel::loadArt,
                actions = emptyList(),
                extraActions = SortMode.entries.map { m ->
                    SheetAction(m.name, m.label, if (m == sortMode) Icons.Filled.Check else Icons.AutoMirrored.Filled.Sort)
                },
                onPick = {},
                onExtra = { sa ->
                    val m = runCatching { SortMode.valueOf(sa.id) }.getOrNull() ?: SortMode.Default
                    if (m == SortMode.Shuffle) shuffleSeed++
                    sortMode = m
                    showSort = false
                },
                onDismiss = { showSort = false },
            )
        }
        if (toast != null) {
            Box(modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp), contentAlignment = Alignment.BottomCenter) {
                Text(
                    toast!!,
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(RoonAccent).padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
        }
    }
}

/** Bumped when what is remembered would be wrong to show: v2, when the local filter began to
 *  match streaming albums at all (their keys, and samples picked without them, were bad); v3,
 *  when "local" came to mean the PC's list of files, which a day's sample must be picked by. */
private const val CACHE_VERSION = "v3|"
private const val STREAMING_KEYS = CACHE_VERSION + "streaming-album-keys"

/** A level as last seen, for showing until it has been read again: all there is of it. */
private fun rememberedPage(items: List<BrowseItem>) = BrowsePage(list = BrowseList(count = items.size), items = items)

/** [home] with the rest of its level read in behind it. */
private suspend fun readThrough(session: BrowseSession, home: BrowsePage): BrowsePage {
    val all = ArrayList(home.items)
    val seen = home.items.mapNotNullTo(HashSet()) { it.itemKey }
    while (all.size < home.totalCount) {
        val more = runCatching { session.page(all.size, 100) }.getOrNull().orEmpty()
        val fresh = more.filter { it.itemKey == null || seen.add(it.itemKey) }
        if (fresh.isEmpty()) break
        all += fresh
    }
    return home.copy(items = all)
}

/** The record a crate or shelf is standing at, and the list it was last matched against. */
private class CrateAnchor {
    var key: String? = null
    var items: List<BrowseItem>? = null
}

/** The style a screen was last switched to, kept across launches under [prefKey]; [default] until
 *  one is picked (or if the stored one is no longer on offer). */
@Composable
fun rememberLibraryStyle(viewModel: RoonViewModel, prefKey: String, default: LibraryStyle, choices: List<LibraryStyle>): Pair<LibraryStyle, (LibraryStyle) -> Unit> {
    val prefs = remember { viewModel.getApplication<android.app.Application>().getSharedPreferences("library_style", android.content.Context.MODE_PRIVATE) }
    var style by remember(prefKey) {
        mutableStateOf(choices.firstOrNull { it.name == prefs.getString(prefKey, null) } ?: default)
    }
    return style to { picked ->
        style = picked
        prefs.edit().putString(prefKey, picked.name).apply()
    }
}

/** The Albums tab: the library as a crate to flick through, or the dense grid. */
@Composable
fun AlbumsScreen(viewModel: RoonViewModel, modifier: Modifier = Modifier) {
    val choices = remember { listOf(LibraryStyle.Crate, LibraryStyle.Grid) }
    val (style, setStyle) = rememberLibraryStyle(viewModel, "albums", LibraryStyle.Crate, choices)
    LibraryBrowser(
        viewModel, "albums", "albums", "Albums",
        modifier = modifier, style = style, libraryFilterChips = true,
        styleChoices = choices, onStyle = setStyle,
    )
}

/** Build the "today's albums" page: windows pulled from random offsets across the level, deduped
 *  and shuffled, keeping only the local library: the albums [local] lists, or without a list,
 *  everything not in a [streaming] service's library.
 *  Seeded by the calendar day, so the selection is the same all day (and across reconnects) and
 *  rolls over to a fresh one each morning.
 *
 *  Local-only is a hard rule here: if the streaming albums could not be read in full, the page
 *  says so instead of showing a sample that might include them. */
private suspend fun buildRandomSample(session: BrowseSession, home: BrowsePage, local: LocalAlbums.Index?, streaming: StreamingAlbums?, sampleSize: Int): BrowsePage {
    if (local == null && streaming?.complete != true) {
        return BrowsePage(message = "Can't pick today's local albums yet: ${streaming?.problem ?: "the streaming library couldn't be read"}. Leave Home and come back to try again.")
    }
    val excluded = streaming?.keys.orEmpty()
    fun keep(item: BrowseItem) = local?.isLocal(item) ?: (albumKey(item) !in excluded)
    fun pageOf(items: List<BrowseItem>) =
        if (items.isEmpty()) BrowsePage(message = "No local albums found in the Roon library.")
        else BrowsePage(list = home.list?.copy(count = items.size), items = items, level = 0)
    if (home.items.isEmpty()) return home // nothing loaded: keep Roon's own message
    val total = home.list?.count ?: home.items.size
    val rnd = kotlin.random.Random(LocalDate.now().toEpochDay())
    // Small library, already fully loaded: filter it directly.
    if (total <= home.items.size) return pageOf(home.items.filter(::keep).shuffled(rnd).take(sampleSize))
    val windowSize = 6
    val collected = LinkedHashMap<String, BrowseItem>()
    var tries = 0
    // Generous headroom: in a library that is mostly streaming, most picks get thrown away.
    val maxTries = (sampleSize / windowSize * 12).coerceAtLeast(40)
    while (collected.size < sampleSize && tries < maxTries) {
        tries++
        val off = rnd.nextInt(0, (total - windowSize).coerceAtLeast(1))
        val window = runCatching { session.page(off, windowSize) }.getOrNull().orEmpty()
        window.forEach { item ->
            if (item.itemKey != null && keep(item)) collected[albumKey(item)] = item
        }
    }
    return pageOf(collected.values.toList().shuffled(rnd).take(sampleSize))
}

/** While music is playing, the only allowed actions are the non-interrupting ones. */
private fun isQueueSafe(item: BrowseItem): Boolean {
    val t = item.title?.lowercase() ?: return false
    return "next" in t || "queue" in t
}

/** "Play Now" / "Play" — the interrupting action we sort to the bottom of the sheet. */
private fun isPlayNow(item: BrowseItem): Boolean {
    val t = item.title?.lowercase() ?: return false
    return "play now" in t || t == "play" || "play from here" in t
}

@Composable
private fun GridView(
    items: List<BrowseItem>,
    style: LibraryStyle,
    viewModel: RoonViewModel,
    header: (@Composable () -> Unit)?,
    firstFocus: FocusRequester,
    canLoadMore: Boolean,
    columns: Int?,
    onLoadMore: () -> Unit,
    onOpen: (BrowseItem) -> Unit,
) {
    // Keyed by what each item is, not by Roon's key for it, so the level being read again behind
    // the screen neither rebuilds the cells nor drops the focus.
    val keys = remember(items) { stableKeys(items) }
    if (style == LibraryStyle.List) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
            header?.let { item { it(); Spacer(Modifier.height(12.dp)) } }
            listItemsIndexed(items, key = { index, _ -> keys[index] }) { index, item ->
                RoonListItem(
                    item.title ?: "—", item.subtitle, imageKey = item.imageKey, fetchArt = viewModel::loadArt,
                    modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = { onOpen(item) },
                )
            }
            if (canLoadMore) item { LoadMoreSentinel(onLoadMore) }
        }
        return
    }
    // Adaptive poster grids are dense: half the old 150/172dp cells (2x the columns).
    val compact = columns == null && style != LibraryStyle.Tile
    val minSize = if (style == LibraryStyle.Circle) 76.dp else if (style == LibraryStyle.Tile) 200.dp else 104.dp
    LazyVerticalGrid(
        columns = if (columns != null) GridCells.Fixed(columns) else GridCells.Adaptive(minSize),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        header?.let { item(span = { GridItemSpan(maxLineSpan) }) { it() } }
        gridItemsIndexed(items, key = { index, _ -> keys[index] }) { index, item ->
            val focusMod = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier
            if (style == LibraryStyle.Tile && item.imageKey.isNullOrEmpty()) {
                ColorTile(item.title ?: "—", modifier = focusMod) { onOpen(item) }
            } else {
                val derived = if (item.imageKey.isNullOrEmpty()) PlaylistCovers.byTitle[item.title].orEmpty() else emptyList()
                PosterCard(item.title, item.subtitle, item.imageKey, viewModel::loadArt, modifier = focusMod, circular = style == LibraryStyle.Circle, mosaicKeys = derived, compact = compact, onClick = { onOpen(item) })
            }
        }
        if (canLoadMore) item(span = { GridItemSpan(maxLineSpan) }) { LoadMoreSentinel(onLoadMore) }
    }
}

/** When this scrolls into view it requests the next page. */
@Composable
private fun LoadMoreSentinel(onLoadMore: () -> Unit) {
    LaunchedEffect(Unit) { onLoadMore() }
    Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = RoonAccent, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun DetailView(page: BrowsePage?, items: List<BrowseItem>, viewModel: RoonViewModel, firstFocus: FocusRequester, canLoadMore: Boolean, playing: Boolean, onLoadMore: () -> Unit, onOpen: (BrowseItem) -> Unit, modifier: Modifier = Modifier) {
    // Header "chips" are verb actions (Play Album, Shuffle, Start Radio). Everything else — tracks and
    // sub-lists, even though tracks are action_list items — renders as rows. While music plays,
    // direct-action chips that would interrupt are hidden (action_list chips open a filtered sheet).
    val actions = items
        .filter { (it.hint == "action" || it.hint == "action_list") && BrowseHeuristics.isActionVerb(it.title) }
        .filter { !playing || it.hint == "action_list" || isQueueSafe(it) }
    val rows = items.filterNot { (it.hint == "action" || it.hint == "action_list") && BrowseHeuristics.isActionVerb(it.title) }
    val headerImage = page?.list?.imageKey ?: items.firstOrNull { !it.imageKey.isNullOrEmpty() }?.imageKey
    // On an album's page a track row names its artist only when it isn't the album's: Roon's track
    // line otherwise repeats the album artist on every row, with each track's writers appended.
    val albumArtist = remember(page) { aboutSubject(page, items)?.takeIf { it.album != null }?.artistLine }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier.fillMaxSize()) {
        if (headerImage != null || !page?.list?.subtitle.isNullOrEmpty()) {
            item {
                Row(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    if (headerImage != null) {
                        Box(modifier = Modifier.size(168.dp).clip(RoundedCornerShape(12.dp))) {
                            AlbumArt(headerImage, sizePx = 460, fetch = viewModel::loadArt, modifier = Modifier.fillMaxSize())
                        }
                        Spacer(Modifier.width(20.dp))
                    }
                    Column(verticalArrangement = Arrangement.Center, modifier = Modifier.height(168.dp)) {
                        Text(page?.list?.title ?: page?.title ?: "", color = RoonTextPrimary, fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        page?.list?.subtitle?.takeIf { it.isNotEmpty() }?.let { Spacer(Modifier.height(6.dp)); Text(it, color = RoonTextSecondary, fontSize = 15.sp) }
                        if (actions.isNotEmpty()) {
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                actions.take(3).forEachIndexed { i, a ->
                                    ActionChip(a.title ?: "Play", modifier = if (i == 0) Modifier.focusRequester(firstFocus) else Modifier) { onOpen(a) }
                                }
                            }
                        }
                    }
                }
            }
        } else if (actions.isNotEmpty()) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                    actions.take(4).forEachIndexed { i, a ->
                        ActionChip(a.title ?: "Play", modifier = if (i == 0) Modifier.focusRequester(firstFocus) else Modifier) { onOpen(a) }
                    }
                }
            }
        }
        listItemsIndexed(rows, key = { index, it -> it.itemKey ?: "det-$index-${it.title.orEmpty()}" }) { index, row ->
            RoonListItem(
                row.title ?: "—", ArtistCredits.trackCredit(row.subtitle, albumArtist), imageKey = row.imageKey, fetchArt = viewModel::loadArt,
                modifier = if (actions.isEmpty() && index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                onClick = { onOpen(row) },
            )
        }
        if (canLoadMore) item { LoadMoreSentinel(onLoadMore) }
    }
}

@Composable
private fun ActionChip(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(if (focused) RoonAccent else RoonSurface)
            .onFocusState { focused = it }
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
    ) {
        androidx.compose.material3.Icon(com.roonshield.ui.components.actionIcon(label), contentDescription = null, tint = if (focused) Color.White else RoonAccent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, color = if (focused) Color.White else RoonTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ToggleChip(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (focused) RoonAccent else if (selected) RoonSurface else Color.Transparent)
            .onFocusState { focused = it }
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            color = if (focused) Color.White else if (selected) RoonAccent else RoonTextSecondary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun SortChip(current: SortMode, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (focused) RoonAccent else RoonSurface)
            .onFocusState { focused = it }
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        androidx.compose.material3.Icon(
            Icons.AutoMirrored.Filled.Sort,
            contentDescription = "Sort",
            tint = if (focused) Color.White else RoonTextSecondary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = if (current == SortMode.Default) "Sort" else current.label,
            color = if (focused) Color.White else RoonTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun ColorTile(name: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val palette = listOf(
        Color(0xFF3E7BFA), Color(0xFF8B5CF6), Color(0xFFEC4899), Color(0xFFF97316),
        Color(0xFF10B981), Color(0xFF06B6D4), Color(0xFFEF4444), Color(0xFFEAB308),
    )
    val base = palette[((name.hashCode() % palette.size) + palette.size) % palette.size]
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1.9f)
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(listOf(base, base.copy(alpha = 0.5f))))
            .onFocusState { focused = it }
            .clickable(onClick = onClick)
            .padding(16.dp),
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(name, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

