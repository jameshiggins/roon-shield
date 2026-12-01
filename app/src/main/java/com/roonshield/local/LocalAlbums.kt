package com.roonshield.local

import com.roonshield.roon.model.BrowseItem
import kotlinx.serialization.Serializable
import java.text.Normalizer

/** One album found as FLAC files in a folder on the music storage. */
@Serializable
data class LocalAlbum(
    val title: String,
    val artist: String = "",
    /** Folder path relative to the storage root. */
    val path: String = "",
    /** The folder's last-modified time, used to skip unchanged folders on a rescan. */
    val modified: Long = 0,
)

/** The result of one full scan of the music storage. */
@Serializable
data class LocalAlbumIndex(
    val root: String,
    val scannedAt: Long,
    /** One entry per folder that holds FLAC files (a multi-disc album has several). */
    val folders: List<LocalAlbum>,
) {
    /** Distinct albums, counting a multi-disc set once. */
    val albumCount: Int get() = folders.map { AlbumNames.title(it.title) + "|" + AlbumNames.artist(it.artist) }.distinct().size
}

/** Name clean-up shared by the scanner and the matcher. Pure, so it is unit-testable. */
object AlbumNames {
    private val BRACKETS = Regex("""\([^)]*\)|\[[^\]]*]|\{[^}]*}""")
    private val DISC_SUFFIX = Regex("""[\s\-–—,:]*\b(disc|disk|cd|vol|volume)\.?\s*\d+\s*$""")
    private val DISC_FOLDER = Regex("""^\s*(disc|disk|cd)\s*\d+\b.*$""", RegexOption.IGNORE_CASE)
    private val MARKS = Regex("""\p{M}+""")
    private val NOT_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val LEADING_ARTICLE = Regex("""^(the|a|an)\s+""")

    private fun base(text: String): String =
        MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase().replace("&", " and ")

    private fun words(text: String): String = NOT_WORD.replace(text, " ").trim()

    /** "Kind Of Blue (Legacy Edition) [Disc 2]" and "Kind of Blue" both become "kind of blue". */
    fun title(raw: String): String {
        val lowered = base(raw)
        val stripped = DISC_SUFFIX.replace(BRACKETS.replace(lowered, " ").trim(), "")
        val cleaned = words(stripped).ifEmpty { words(lowered) }
        return LEADING_ARTICLE.replace(cleaned, "").ifEmpty { cleaned }
    }

    fun artist(raw: String): String = LEADING_ARTICLE.replace(words(base(raw)), "")

    /** True for a folder that is just one disc of an album, such as "CD1" or "Disc 2". */
    fun isDiscFolder(name: String): Boolean = DISC_FOLDER.matches(name)

    private val FILLER = setOf("and", "the", "feat", "featuring", "with", "orchestra", "band", "ensemble", "quartet", "trio", "quintet")
    private fun isVarious(artist: String) = artist.isEmpty() || artist.startsWith("various") || artist == "va" || artist == "unknown artist"

    /** Whether two already-normalised artist names plausibly mean the same act. */
    fun sameArtist(a: String, b: String): Boolean {
        if (isVarious(a) || isVarious(b) || a == b) return true
        if (a.contains(b) || b.contains(a)) return true
        val wordsA = a.split(' ').filter { it.length >= 3 && it !in FILLER }.toSet()
        return b.split(' ').any { it in wordsA }
    }
}

/**
 * Answers "is this Roon album one of the FLAC albums on the storage?". The album title must match
 * after clean-up, and the artist must plausibly be the same.
 */
class LocalAlbumMatcher(index: LocalAlbumIndex) {
    private val artistsByTitle: Map<String, Set<String>> =
        index.folders.groupBy({ AlbumNames.title(it.title) }, { AlbumNames.artist(it.artist) })
            .filterKeys { it.isNotEmpty() }
            .mapValues { it.value.toSet() }

    fun matches(item: BrowseItem): Boolean = matches(item.title.orEmpty(), item.subtitle.orEmpty())

    fun matches(title: String, artist: String): Boolean {
        val artists = artistsByTitle[AlbumNames.title(title)] ?: return false
        val wanted = AlbumNames.artist(artist)
        return artists.any { AlbumNames.sameArtist(it, wanted) }
    }
}
