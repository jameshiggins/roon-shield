package com.roonshield.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roonshield.roon.ConnectionState
import com.roonshield.ui.browse.AlbumsScreen
import com.roonshield.ui.browse.LibraryBrowser
import com.roonshield.ui.browse.LibraryStyle
import com.roonshield.ui.components.LocalImmersive
import com.roonshield.ui.components.LocalNavRailFocus
import com.roonshield.ui.components.NavRailItem
import com.roonshield.ui.components.NowPlayingBar
import com.roonshield.ui.components.RoonLogo
import com.roonshield.ui.connect.ConnectScreen
import com.roonshield.ui.home.HomeScreen
import com.roonshield.ui.nowplaying.NowPlayingScreenV2
import com.roonshield.ui.nowplaying.rememberArtistLine
import com.roonshield.ui.queue.QueueScreenV2
import com.roonshield.ui.search.SearchScreenV2
import com.roonshield.ui.settings.SettingsScreen
import com.roonshield.ui.theme.RoonAccent
import com.roonshield.ui.theme.RoonBackground
import com.roonshield.ui.theme.RoonSurface
import com.roonshield.ui.theme.RoonTextPrimary
import com.roonshield.ui.zones.ZoneOverlay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private val MENU_WIDTH = 228.dp
private val HANDLE_WIDTH = 24.dp

private data class NavItem(val id: String, val label: String, val icon: ImageVector)

private val NAV_ITEMS = listOf(
    NavItem("home", "Home", Icons.Filled.Home),
    NavItem("albums", "Albums", Icons.Filled.Album),
    NavItem("artists", "Artists", Icons.Filled.Groups),
    NavItem("playlists", "Playlists", Icons.AutoMirrored.Filled.QueueMusic),
    NavItem("listenlater", "Listen Later", Icons.Filled.WatchLater),
    NavItem("search", "Search", Icons.Filled.Search),
    NavItem("queue", "Queue", Icons.AutoMirrored.Filled.QueueMusic),
    NavItem("settings", "Settings", Icons.Filled.Settings),
    NavItem("nowplaying", "Now Playing", Icons.Filled.PlayCircle),
)

@Composable
fun RoonApp(viewModel: RoonViewModel) {
    val connection by viewModel.connectionState.collectAsState()
    val booting by viewModel.booting.collectAsState()
    val everConnected by viewModel.everConnected.collectAsState()

    Box(modifier = Modifier.fillMaxSize().background(RoonBackground)) {
        when {
            connection is ConnectionState.Connected -> MainScaffold(viewModel)
            // Transient drop while auto-reconnect runs: keep the main UI mounted (so Home, browse
            // stacks and the daily sample survive) and just show a small overlay.
            everConnected -> {
                MainScaffold(viewModel)
                ReconnectingOverlay()
            }
            booting && connection is ConnectionState.Idle -> BootSplash()
            else -> ConnectScreen(viewModel)
        }
    }
}

@Composable
private fun ReconnectingOverlay() {
    Box(modifier = Modifier.fillMaxSize().padding(top = 16.dp), contentAlignment = Alignment.TopCenter) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .background(RoonSurface, shape = RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            CircularProgressIndicator(color = RoonAccent, modifier = Modifier.height(16.dp).width(16.dp))
            Spacer(Modifier.width(10.dp))
            Text("Reconnecting to Roon Core…", color = RoonTextPrimary, fontSize = 13.sp)
        }
    }
}

@Composable
private fun BootSplash() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            RoonLogo(height = 40.dp, tint = RoonTextPrimary)
            Spacer(Modifier.height(20.dp))
            CircularProgressIndicator(color = RoonAccent, modifier = Modifier.height(24.dp).width(24.dp))
        }
    }
}

@Composable
private fun MainScaffold(viewModel: RoonViewModel) {
    var selected by remember { mutableStateOf(viewModel.initialTab ?: "home") }
    var lastTab by remember { mutableStateOf("home") }
    var showZones by remember { mutableStateOf(false) }
    val activeZone by viewModel.activeZone.collectAsState()
    val zones by viewModel.zones.collectAsState()
    val activeZoneId by viewModel.activeZoneId.collectAsState()
    val firstNavFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    // False only while the first open is deciding between Home and Now Playing (see below).
    var routed by remember { mutableStateOf(viewModel.initialTab != null) }
    // The screen takes the focus as it opens. The menu is only the fallback anchor, for a screen
    // that has still not taken it after a while: opening it at once made it flash at every launch.
    val contentFocused = remember { booleanArrayOf(false) }
    androidx.compose.runtime.LaunchedEffect(routed) {
        if (routed) {
            kotlinx.coroutines.delay(2500)
            if (!contentFocused[0]) runCatching { firstNavFocus.requestFocus() }
        }
    }

    // Listen Later only appears when the Core actually has the tag.
    val listenLaterAvailable by viewModel.listenLaterAvailable.collectAsState()
    val navItems = if (listenLaterAvailable) NAV_ITEMS else NAV_ITEMS.filter { it.id != "listenlater" }

    // Idle takeover: after 30s of no input while music plays, the app switches to full-screen Now
    // Playing and stays there. Keys then act on Now Playing as normal (▼ opens the info panel) and
    // Back returns to where you were. If the music stops before anyone touches the remote, it drops
    // back on its own. Already on Now Playing → nothing to take over.
    val screensaver by viewModel.screensaver.collectAsState()
    var enteredViaScreensaver by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(screensaver) {
        if (screensaver) {
            if (selected != "nowplaying") { lastTab = selected; selected = "nowplaying"; enteredViaScreensaver = true }
        } else if (enteredViaScreensaver) {
            if (selected == "nowplaying" && viewModel.activeZone.value?.isPlaying != true) selected = lastTab
            enteredViaScreensaver = false
        }
    }

    fun goNowPlaying() {
        if (selected != "nowplaying") lastTab = selected
        selected = "nowplaying"
    }

    // Opening the app while music is already playing lands on Now Playing; otherwise the regular
    // screen. Zone state arrives just after connect, so wait briefly for it behind the splash
    // rather than flashing Home first. An explicit start_tab deep link always wins.
    val openEpoch by viewModel.openEpoch.collectAsState()
    androidx.compose.runtime.LaunchedEffect(openEpoch) {
        if (viewModel.initialTab != null) {
            viewModel.initialTab = null // honour the deep link for this open only; later opens route normally
        } else {
            val zone = withTimeoutOrNull(1500) { viewModel.activeZone.first { it != null } }
            if (zone?.isPlaying == true) goNowPlaying()
        }
        routed = true
    }
    // A start_tab deep link that arrived while already running (onNewIntent).
    val tabRequest by viewModel.tabRequest.collectAsState()
    androidx.compose.runtime.LaunchedEffect(tabRequest) {
        val tab = tabRequest ?: return@LaunchedEffect
        if (tab == "nowplaying") goNowPlaying() else if (NAV_ITEMS.any { it.id == tab }) selected = tab
        viewModel.consumeTabRequest()
    }
    if (!routed) {
        BootSplash()
        return
    }

    // Now Playing is a full-screen display: no nav rail, no footer. Back returns to the last tab.
    if (selected == "nowplaying") {
        BackHandler { selected = lastTab }
        NowPlayingScreenV2(viewModel, modifier = Modifier.fillMaxSize())
        return
    }

    // The menu is a drawer over the left of the screen, out of sight while a screen is in use so
    // the screen gets the full width. It is open exactly while it holds the focus: ◀ at a screen's
    // left edge (or Back at the top of a screen) moves focus into it and it slides in; ▶, or
    // picking a tab, moves focus out and it slides away.
    var menuOpen by remember { mutableStateOf(false) }
    val immersive = remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val menuShift by animateDpAsState(if (menuOpen) 0.dp else -MENU_WIDTH, tween(200), label = "menu")
    val scrim by animateFloatAsState(if (menuOpen) 0.5f else 0f, tween(200), label = "scrim")
    // Declared before the screen's own handlers, which therefore win: Back climbs out of an album
    // first, and only at the top of a screen brings the menu out. Back in the menu leaves the app.
    BackHandler(enabled = !menuOpen) { runCatching { firstNavFocus.requestFocus() } }
    // Putting the menu away: focus goes back to whatever on the screen had it before, wherever
    // in the menu it was left from.
    val screenFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val menuFocused = remember { booleanArrayOf(false) }
    fun hideMenu() {
        // Across to whatever is nearest on the screen; into the screen anywhere, failing that.
        // (Not by restoring the last focus: Compose's focus restorer released a pinned lazy-list
        // item twice - "Release should only be called once" - and took the app down.)
        runCatching { focusManager.moveFocus(FocusDirection.Right) }
        if (menuFocused[0]) runCatching { screenFocus.requestFocus() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Content + footer
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .onFocusChanged { contentFocused[0] = it.hasFocus }
                    .focusGroup()
                    // ◀ that nothing on the screen wanted: move left if there is anywhere to go,
                    // and open the menu if there isn't. A held key stops at the edge instead, so
                    // running back along a row doesn't overshoot into the menu.
                    .onKeyEvent { ev ->
                        if (ev.key != Key.DirectionLeft || ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                        // (Guarded: moving focus across a lazy grid has thrown "Release should only
                        // be called once" from inside Compose, which took the app down mid-press.)
                        val moved = runCatching { focusManager.moveFocus(FocusDirection.Left) }.getOrDefault(true)
                        if (!moved && ev.nativeKeyEvent.repeatCount == 0) {
                            runCatching { firstNavFocus.requestFocus() }
                        }
                        true
                    },
            ) {
                Box(modifier = Modifier.weight(1f).fillMaxSize().focusRequester(screenFocus).focusGroup()) {
                    androidx.compose.runtime.CompositionLocalProvider(LocalNavRailFocus provides firstNavFocus, LocalImmersive provides immersive) {
                        Content(selected, viewModel, onSelect = { selected = it })
                    }
                }
                val playing = activeZone?.nowPlaying
                // Put away while a screen has asked for the whole page (see LocalImmersive).
                if (!immersive.value) NowPlayingBar(
                    zone = activeZone,
                    artist = rememberArtistLine(viewModel, playing?.threeLine?.line3, (playing?.twoLine ?: playing?.oneLine)?.line2),
                    fetchArt = viewModel::loadArt,
                    onOpenNowPlaying = { goNowPlaying() },
                    onPlayPause = viewModel::playPause,
                    onNext = viewModel::next,
                    onOpenZones = { showZones = true },
                )
            }

            // Where the menu is while it is away: a tab on the left edge, the way a drawer shows
            // its handle, carrying the menu mark and the icon of the tab you are in. It slides off
            // as the menu slides on.
            val handleShift by animateDpAsState(if (menuOpen || immersive.value) -HANDLE_WIDTH else 0.dp, tween(200), label = "handle")
            val handleShape = androidx.compose.foundation.shape.RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)
            Column(
                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.CenterStart)
                    .offset { IntOffset(handleShift.roundToPx(), 0) }
                    .width(HANDLE_WIDTH)
                    .background(com.roonshield.ui.theme.RoonSurfaceVariant, handleShape)
                    .padding(vertical = 14.dp),
            ) {
                Icon(Icons.Filled.Menu, contentDescription = null, tint = RoonTextPrimary.copy(alpha = 0.85f), modifier = Modifier.size(16.dp))
                Box(modifier = Modifier.size(width = 12.dp, height = 1.dp).background(Color.White.copy(alpha = 0.18f)))
                navItems.firstOrNull { it.id == selected }?.let {
                    Icon(it.icon, contentDescription = null, tint = com.roonshield.ui.theme.RoonAccent, modifier = Modifier.size(16.dp))
                }
            }
            if (scrim > 0f) Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = scrim)))

            Column(
                modifier = Modifier
                    .offset { IntOffset(menuShift.roundToPx(), 0) }
                    .width(MENU_WIDTH)
                    .fillMaxHeight()
                    .background(RoonSurface)
                    .onFocusChanged { menuOpen = it.hasFocus; menuFocused[0] = it.hasFocus }
                    // ▶ anywhere in the menu puts it away.
                    .onPreviewKeyEvent { ev ->
                        if (ev.key != Key.DirectionRight) return@onPreviewKeyEvent false
                        if (ev.type == KeyEventType.KeyDown) hideMenu()
                        true
                    }
                    .focusGroup()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                RoonLogo(height = 22.dp, tint = RoonTextPrimary)
                Spacer(Modifier.height(14.dp))
                navItems.forEach { item ->
                    NavRailItem(
                        label = item.label,
                        icon = item.icon,
                        selected = selected == item.id,
                        // The menu opens on the tab you are in.
                        modifier = if (selected == item.id) Modifier.focusRequester(firstNavFocus) else Modifier,
                        onClick = {
                            when {
                                item.id == "nowplaying" -> goNowPlaying()
                                // Picking the tab already showing just puts the menu away.
                                selected == item.id -> hideMenu()
                                else -> selected = item.id
                            }
                        },
                    )
                }
            }
        }

        if (showZones) {
            ZoneOverlay(
                zones = zones,
                activeZoneId = activeZoneId,
                onSelect = { viewModel.setZone(it); showZones = false },
                onNudgeVolume = viewModel::nudgeVolume,
                onToggleMute = viewModel::toggleMute,
                onClose = { showZones = false },
            )
        }
    }
}

@Composable
private fun Content(selected: String, viewModel: RoonViewModel, onSelect: (String) -> Unit) {
    when (selected) {
        "home" -> HomeScreen(viewModel)
        "albums" -> AlbumsScreen(viewModel)
        "artists" -> LibraryBrowser(viewModel, "artists", "artists", "Artists", style = LibraryStyle.Circle)
        "playlists" -> LibraryBrowser(viewModel, "playlists", "playlists", "Playlists", style = LibraryStyle.Grid)
        // Native Roon "Listen Later" tag (Library -> Tags) — full browse with play/queue actions.
        "listenlater" -> LibraryBrowser(
            viewModel, "listenlater", "browse", "Listen Later",
            style = LibraryStyle.Grid,
            rootPath = listOf("Library", "Tags", "Listen Later"),
        )
        "search" -> SearchScreenV2(viewModel)
        "queue" -> QueueScreenV2(viewModel)
        "settings" -> SettingsScreen(viewModel)
        "nowplaying" -> NowPlayingScreenV2(viewModel)
    }
}
