package com.roonshield.roon

import java.text.Normalizer

/**
 * Roon credits music at two levels, and its API only labels one of them usefully:
 *  - an **album** row's subtitle is the album artist — who the record is filed under;
 *  - a **track**'s artist line (a track row's subtitle, Now Playing's second line) is every primary
 *    credit on that track: the performer, then writers and guests — "Big Thief / Adrianne Lenker".
 *
 * Shown raw, the track line reads as a list of contributors where the Roon app shows the artist.
 * These helpers put the album artist back in its place. Pure; tested.
 */
object ArtistCredits {

    private val marks = Regex("\\p{Mn}+")
    private val separators = Regex("\\s+/\\s+|,\\s+|;\\s+")

    private val linkMarkup = Regex("\\[\\[\\d+\\|([^\\]]*)\\]\\]")

    /** An artist line as text. Search results for streaming albums mark each name up as a link,
     *  "[[13320826|Leon Fleisher]]"; this leaves the name. */
    fun plain(line: String?): String? = line?.let { linkMarkup.replace(it, "$1") }

    /** The individual names in an artist line. */
    fun names(line: String?): List<String> =
        line?.split(separators)?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct() ?: emptyList()

    private fun norm(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFD).replace(marks, "").lowercase()
            .replace("&", " and ").replace(Regex("[^a-z0-9]+"), " ").trim()
            .removePrefix("the ")

    /** The same act, give or take an ensemble suffix: "Miles Davis" is "Miles Davis Quintet". */
    fun sameAct(a: String, b: String): Boolean {
        val x = norm(a); val y = norm(b)
        if (x.isEmpty() || y.isEmpty()) return false
        if (x == y) return true
        val (short, long) = if (x.length <= y.length) x to y else y to x
        return short.length >= 5 && " $long ".contains(" $short ")
    }

    /** True when [trackLine] credits [act] — the whole billing or any one name in it. */
    fun credits(trackLine: String?, act: String?): Boolean {
        if (trackLine.isNullOrBlank() || act.isNullOrBlank()) return false
        val billed = names(trackLine) + trackLine
        return (names(act) + act).any { name -> billed.any { sameAct(it, name) } }
    }

    /** Which of the library's same-titled albums a track belongs to, by its artist: the one its
     *  credits name, else the only one there is. [albumArtists] are those albums' artist lines. */
    fun pickAlbumArtist(trackLine: String?, albumArtists: List<String>): String? =
        albumArtists.firstOrNull { credits(trackLine, it) } ?: albumArtists.singleOrNull()

    /** The artist line to show for a playing track: the album's artist when the track is theirs,
     *  otherwise the track's own credits — on a compilation ("Various Artists") or a guest's
     *  track, those are the only thing that says who is playing. */
    fun display(trackLine: String?, albumArtist: String?): String? =
        if (credits(trackLine, albumArtist)) albumArtist else trackLine?.takeIf { it.isNotBlank() } ?: albumArtist

    /** What to print under a track on its album's page: nothing when the credits only repeat the
     *  album's artist (plus contributors), the credits themselves when someone else is playing. */
    fun trackCredit(trackLine: String?, albumArtist: String?): String? =
        if (credits(trackLine, albumArtist)) null else trackLine
}
