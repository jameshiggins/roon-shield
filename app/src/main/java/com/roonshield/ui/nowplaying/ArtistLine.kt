package com.roonshield.ui.nowplaying

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import com.roonshield.roon.ArtistCredits
import com.roonshield.roon.RoonLog
import com.roonshield.ui.RoonViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Finds who an album is filed under. Now Playing only carries the track's credits (performer plus
 * writers and guests), so the album's own artist is looked up the way a person would: search Roon
 * for the album title and read the artist off the matching album. Answers are kept for the run; a
 * scratch browse session is used, so no screen's cursor is disturbed.
 */
internal object AlbumArtistLookup {

    /** Album title (lower-cased) -> the artist line of every album Roon found under that title. */
    val byTitle = mutableStateMapOf<String, List<String>>()

    private val asked = HashSet<String>() // queries already answered
    private val searching = Mutex() // one search cursor: lookups must not interleave

    fun key(album: String) = album.trim().lowercase()

    /** Looks [album] up by title. A title as common as "Greatest Hits" returns hundreds of other
     *  people's records, so when none of the hits is credited on [trackLine] the search is narrowed
     *  once with the track's first-billed name. */
    suspend fun resolve(viewModel: RoonViewModel, album: String, trackLine: String?) {
        val key = key(album)
        query(viewModel, key, album)
        if (ArtistCredits.pickAlbumArtist(trackLine, byTitle[key].orEmpty()) != null) return
        val billed = ArtistCredits.names(trackLine).firstOrNull() ?: return
        query(viewModel, key, "$album $billed")
    }

    private suspend fun query(viewModel: RoonViewModel, key: String, text: String) {
        if (text in asked) return
        searching.withLock {
            if (text in asked) return
            try {
                val session = viewModel.browseSession("album-artist", "search")
                val found = session.search(text)
                // No reply is not "no such album": leave it unanswered so the next track retries.
                if (found.items.isEmpty() && found.message != null) return
                val albums = found.items.firstOrNull { it.title.equals("Albums", ignoreCase = true) }?.itemKey
                    ?.let { session.open(it).items }.orEmpty()
                // Library albums come first in Roon's results, so they win a tie on the artist.
                val artists = albums.filter { key(it.title.orEmpty()) == key }
                    .mapNotNull { ArtistCredits.plain(it.subtitle)?.takeIf(String::isNotBlank) }
                byTitle[key] = (byTitle[key].orEmpty() + artists).distinct()
                asked += text
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RoonLog.w("AlbumArtist", "lookup failed for $text: ${e.message}")
            }
        }
    }
}

/**
 * The artist line to show for a playing track: the album's artist as Roon files it, in place of
 * the track's full list of contributors ([ArtistCredits.display]). Roon's own line shows until the
 * album has been looked up, and stays when the track isn't the album artist's.
 */
@Composable
internal fun rememberArtistLine(viewModel: RoonViewModel, album: String?, trackLine: String?): String? {
    val title = album?.takeIf { it.isNotBlank() }
    LaunchedEffect(title, trackLine) { if (title != null) AlbumArtistLookup.resolve(viewModel, title, trackLine) }
    val albumArtists = title?.let { AlbumArtistLookup.byTitle[AlbumArtistLookup.key(it)] }.orEmpty()
    return ArtistCredits.display(trackLine, ArtistCredits.pickAlbumArtist(trackLine, albumArtists))
}
