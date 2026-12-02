package com.roonshield.ui.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roonshield.roon.BrowseHeuristics
import com.roonshield.roon.BrowsePage
import com.roonshield.roon.model.BrowseItem
import com.roonshield.ui.components.onFocusState
import com.roonshield.ui.theme.RoonAccent
import com.roonshield.ui.theme.RoonSurface
import com.roonshield.ui.theme.RoonTextPrimary
import com.roonshield.ui.theme.RoonTextSecondary
import com.roonshield.wiki.AlbumFacts
import com.roonshield.wiki.AlbumFactsService
import com.roonshield.wiki.WikiEntry
import com.roonshield.wiki.WikipediaService
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * What the browse screens can say about a record and who made it. [album] is null on an artist's
 * own page, where only the artist half applies. Filled in as the lookups land; [loading] until the
 * last one has.
 */
internal data class About(
    val album: String?,
    val artistLine: String?,
    val artistName: String? = null,
    val facts: AlbumFacts? = null,
    val albumEntry: WikiEntry? = null,
    val artistEntry: WikiEntry? = null,
    val loading: Boolean = true,
)

/** Looks up the write-ups for an album and its (first-billed) artist. The artist is resolved
 *  through an album of theirs — [album], or [knownAlbum] when the page is the artist's own — so a
 *  shared name can't bring up somebody else's biography. */
@Composable
internal fun rememberAbout(album: String?, artistLine: String?, knownAlbum: String? = album): About {
    val about by produceState(About(album, artistLine), album, artistLine, knownAlbum) {
        val artistName = WikipediaService.artistNames(artistLine).firstOrNull()
        value = About(album, artistLine, artistName)
        coroutineScope {
            // The album page first: the facts and the artist lookup both start from it.
            val albumEntry = album?.let { WikipediaService.albumInfo(it, artistLine) }
            value = value.copy(albumEntry = albumEntry)
            val facts = async { album?.let { AlbumFactsService.albumFacts(it, artistLine) } }
            val artist = async { artistName?.let { WikipediaService.artistInfo(it, knownAlbum, artistLine) } }
            value = value.copy(facts = facts.await(), artistEntry = artist.await(), loading = false)
        }
    }
    return about
}

/** Whose write-up a detail level calls for. [album] is null on an artist's own page, where
 *  [knownAlbum] (one of the records listed there) still says which act of that name it is. */
internal data class AboutSubject(val album: String?, val artistLine: String?, val knownAlbum: String? = album)

/** The subject of a detail level, read off Roon's own page: an album's page leads with "Play
 *  Album" and is titled album / artist; an artist's leads with "Play Artist". Null for anything
 *  else (playlists, genres, tags), which has no write-up to show. */
internal fun aboutSubject(page: BrowsePage?, items: List<BrowseItem>): AboutSubject? {
    val title = page?.list?.title?.takeIf { it.isNotBlank() } ?: return null
    fun leadsWith(verb: String) = items.any { it.title.equals(verb, ignoreCase = true) }
    return when {
        leadsWith("Play Album") -> AboutSubject(title, page?.list?.subtitle?.takeIf { it.isNotBlank() })
        leadsWith("Play Artist") -> AboutSubject(
            album = null,
            artistLine = title,
            // The artist's albums are the rows with covers; any one of them identifies the act.
            knownAlbum = items.firstOrNull { !it.imageKey.isNullOrEmpty() && !BrowseHeuristics.isActionVerb(it.title) }?.title,
        )
        else -> null
    }
}

/** Release facts as label / value rows; nothing at all when there are none. [compact] keeps to
 *  one line each and the four that fit beside the crate. */
@Composable
internal fun FactRows(facts: AlbumFacts?, modifier: Modifier = Modifier, compact: Boolean = false) {
    val rows = facts?.rows.orEmpty().let { all -> if (compact) all.filterNot { it.first == "Producer" } else all }
    if (rows.isEmpty()) return
    Column(modifier = modifier) {
        rows.forEach { (label, value) ->
            Row(modifier = Modifier.padding(vertical = 1.dp)) {
                Text(label, color = RoonTextSecondary, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.width(68.dp))
                Text(
                    value,
                    color = RoonTextPrimary.copy(alpha = 0.92f), fontSize = 12.sp, lineHeight = 16.sp,
                    maxLines = if (compact) 1 else 3, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * The full write-up beside an album's (or artist's) track list: release facts, the album's
 * article, then the artist's. Focusable so ▲/▼ scroll it; ◀ goes back to the tracks.
 */
@Composable
internal fun AboutPane(about: About, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(shape)
            .background(RoonSurface)
            .border(if (focused) 2.dp else 1.dp, if (focused) RoonAccent else Color.White.copy(alpha = 0.06f), shape)
            .onFocusState { focused = it }
            .onKeyEvent { ev ->
                // Scroll while there is somewhere to go; at either end the key moves focus as usual.
                val by = when (ev.key) {
                    Key.DirectionDown -> if (scroll.value < scroll.maxValue) 260f else return@onKeyEvent false
                    Key.DirectionUp -> if (scroll.value > 0) -260f else return@onKeyEvent false
                    else -> return@onKeyEvent false
                }
                if (ev.type == KeyEventType.KeyDown) scope.launch { scroll.animateScrollBy(by) }
                true
            }
            .focusable()
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Column(modifier = Modifier.weight(1f).verticalScroll(scroll)) {
            if (about.album != null) {
                Heading("ABOUT THE ALBUM")
                if (about.facts?.rows.orEmpty().isNotEmpty()) {
                    FactRows(about.facts, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                }
                Article(about.albumEntry, about.loading && about.albumEntry == null, "No Wikipedia article found for this album.")
                Spacer(Modifier.height(18.dp))
            }
            if (about.artistName != null) {
                Heading("ABOUT ${about.artistName.uppercase()}")
                about.artistEntry?.description?.let {
                    Text(it, color = RoonTextPrimary, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                }
                Article(about.artistEntry, about.loading, "No Wikipedia article found for this artist.")
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (focused) "From Wikipedia   ·   ▲ ▼ scroll" else "From Wikipedia   ·   ▶ to read",
            color = if (focused) RoonAccent else RoonTextSecondary,
            fontSize = 11.sp, lineHeight = 14.sp,
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, color = RoonAccent, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Article(entry: WikiEntry?, loading: Boolean, missing: String) {
    when {
        entry != null -> {
            val paragraphs = remember(entry) { entry.extract.split(Regex("\n+")).map(String::trim).filter(String::isNotEmpty) }
            paragraphs.forEachIndexed { i, paragraph ->
                if (i > 0) Spacer(Modifier.height(10.dp))
                Text(paragraph, color = Color.White.copy(alpha = 0.88f), fontSize = 13.sp, lineHeight = 20.sp)
            }
        }
        loading -> Text("Looking it up…", color = RoonTextSecondary, fontSize = 13.sp)
        else -> Text(missing, color = RoonTextSecondary, fontSize = 13.sp)
    }
}
