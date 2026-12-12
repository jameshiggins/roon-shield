package com.roonshield.roon

import com.roonshield.roon.model.BrowseItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

private const val AREA = "LocalAlbums"

/**
 * Which albums in the Roon library are files in the music folder.
 *
 * Roon's Extension API does not say where an album is stored, and working it out from the other
 * side — everything that is not in a streaming service's favourites — misses every streaming album
 * that was added to the library without being favourited. So the fact comes from the files: the PC
 * that serves the music folder lists the albums in it (`scripts/local-albums.ps1`) and puts the
 * list in this app's files folder. An album is local when that list has it.
 *
 * The list names albums by their folders and tags; Roon names them from its own metadata. The two
 * mostly agree, and [Index.isLocal] is forgiving about the rest (accents, punctuation, editions in
 * brackets, "Vol." against "Volume", a title that carries the artist's name in one and not the
 * other). A wrong "local" needs the same artist and a title one contains the other of, so it is
 * another edition of a record that is on the shelf, which is the right side to err on.
 */
object LocalAlbums {

    @Serializable
    private class Manifest(val albums: List<Entry> = emptyList())

    /** [back] is what the PC found when it looked for this album's back cover and had the
     *  picture checked (`scripts/back-covers.py`): the file's name under `backcovers/`, an empty
     *  string for "looked, there isn't one", or absent for "not looked yet". */
    @Serializable
    private class Entry(
        val artists: List<String> = emptyList(),
        val titles: List<String> = emptyList(),
        val back: String? = null,
        /** Likewise the whole disc, and something from inside the case (booklet, inner sleeve). */
        val disc: String? = null,
        /** A close-up of a record's label, as photographed. */
        val label: String? = null,
        val booklet: String? = null,
        /** The booklet's pages (or a record's inserts and inner sleeves), in reading order. */
        val pages: List<String> = emptyList(),
    )

    /** An album on file as the index holds it: its title, and its [Entry.back]. */
    internal class Filed(val title: String, val back: String?, val disc: String?, val label: String?, val booklet: String?, val pages: List<String>)

    private val json = Json { ignoreUnknownKeys = true }

    /** The albums on file, ready to be asked about. */
    class Index internal constructor(private val byArtist: Map<String, List<Filed>>, val size: Int) {
        private val answers = ConcurrentHashMap<String, Any>()

        /** Whether [item], an album row from the library, is one of the albums on file. */
        fun isLocal(item: BrowseItem): Boolean = filed(item) != null

        /** The checked back cover for [item]: its file name under `backcovers/`; an empty string
         *  if the PC looked and there isn't one; null if it is not on file or not looked at yet. */
        fun backFor(item: BrowseItem): String? = filed(item)?.back

        /** The files, under `backcovers/`, of the pictures of what is inside [item]'s case: the
         *  disc and a booklet page or inner sleeve. Either may be null (none found, or not looked). */
        fun insideFor(item: BrowseItem): Pair<String?, String?> =
            filed(item).let { it?.disc?.takeIf(String::isNotEmpty) to it?.booklet?.takeIf(String::isNotEmpty) }

        /** The file, under `backcovers/`, of a close-up of [item]'s record label, or null. */
        fun labelFor(item: BrowseItem): String? = filed(item)?.label?.takeIf(String::isNotEmpty)

        /** The files of [item]'s booklet pages, in order; empty when there is no booklet on file. */
        fun pagesFor(item: BrowseItem): List<String> = filed(item)?.pages.orEmpty()

        private fun filed(item: BrowseItem): Filed? {
            val title = item.title ?: return null
            return answers.getOrPut("$title\u0000${item.subtitle.orEmpty()}") { find(norm(title), artistNames(item.subtitle)) ?: NONE } as? Filed
        }

        private fun find(title: String, artists: List<String>): Filed? {
            if (title.isEmpty()) return null
            for (name in artists) byArtist[name]?.let { match(title, it) }?.let { return it }
            // The credit and the folder can differ by more than spelling ("Beck with Sierra
            // Ferrell" in the folder of "Beck"): a name inside the other's will do.
            for (name in artists) {
                if (name.length < 4) continue
                for ((known, albums) in byArtist) {
                    if (known.length >= 4 && (known in name || name in known)) match(title, albums)?.let { return it }
                }
            }
            return null
        }

        private fun match(title: String, albums: List<Filed>): Filed? =
            albums.firstOrNull { it.title == title } ?: albums.firstOrNull { album ->
                val other = album.title
                val short = if (title.length < other.length) title else other
                val long = if (title.length < other.length) other else title
                // As whole words, at either end or in the middle: "write about love" in "belle
                // and sebastian write about love".
                short.length >= 4 && (long.startsWith("$short ") || long.endsWith(" $short") || " $short " in long)
            }

        private companion object { val NONE = Any() }
    }

    /** The index for a list as `local-albums.ps1` writes it, or null if it can't be read or names
     *  nothing (an empty list must not make the whole library look non-local). */
    fun parse(text: String): Index? = runCatching {
        val manifest = json.decodeFromString(Manifest.serializer(), text.removePrefix("﻿"))
        val byArtist = HashMap<String, MutableList<Filed>>()
        for (entry in manifest.albums) {
            val titles = entry.titles.map(::norm).filter { it.isNotEmpty() }.distinct()
            if (titles.isEmpty()) continue
            val names = entry.artists.flatMap { artistNames(it) }.distinct().ifEmpty { listOf("") }
            for (name in names) byArtist.getOrPut(name) { ArrayList() }.addAll(titles.map { Filed(it, entry.back, entry.disc, entry.label, entry.booklet, entry.pages) })
        }
        if (byArtist.isEmpty()) null else Index(byArtist, manifest.albums.size)
    }.getOrNull()

    private val MARKS = Regex("\\p{Mn}+")
    private val BRACKETED = Regex("\\([^)]*\\)|\\[[^\\]]*]")
    private val APOSTROPHES = Regex("[’'`]")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val VOLUME = Regex("\\b(volume|vol)\\b")
    private val CREDIT_BREAKS = Regex("\\s*/\\s*|,\\s+|\\s+with\\s+|\\s+feat\\.?\\s+|\\s+×\\s+", RegexOption.IGNORE_CASE)
    private val LINK = Regex("""\[\[[^|\]]*\|([^\]]*)]]""")

    /** A name with everything that varies between a folder, a tag and Roon's own spelling taken
     *  out: case, accents, punctuation, bracketed editions and years, a leading "the". */
    internal fun norm(text: String): String {
        fun fold(s: String) = NOT_WORD.replace(
            VOLUME.replace(APOSTROPHES.replace(s.replace("&", " and ").replace("×", "x"), ""), "vol"),
            " ",
        ).trim().removePrefix("the ")
        val plain = MARKS.replace(Normalizer.normalize(text.replace(LINK, "$1"), Normalizer.Form.NFD), "").lowercase()
        // A title that is all brackets ("(Dare)") keeps its words; the brackets go either way.
        return fold(BRACKETED.replace(plain, " ")).ifEmpty { fold(plain) }
    }

    /** Every name an artist line might be filed under: each credited name, and the line whole. */
    internal fun artistNames(line: String?): List<String> {
        val plain = line?.replace(LINK, "$1")?.takeIf { it.isNotBlank() } ?: return listOf("")
        return (plain.split(CREDIT_BREAKS) + plain).map(::norm).filter { it.isNotEmpty() }.distinct().ifEmpty { listOf("") }
    }

    // ---- the list on this device ----

    /** Where the PC puts the list: the app's own external files folder. Set once at start-up. */
    @Volatile var file: File? = null

    @Volatile private var loaded: Pair<Long, Index?>? = null

    /** The index as last read, without touching the disk: safe to call while composing. */
    fun peek(): Index? = loaded?.second

    /** The index for the list now on the device, read again only if the file has changed. Null
     *  when there is no list (the PC has not sent one), in which case callers fall back to
     *  telling local from streaming by the streaming services' own lists. */
    suspend fun current(): Index? = withContext(Dispatchers.IO) {
        val f = file ?: return@withContext null
        val stamp = if (f.isFile) f.lastModified() else 0L
        loaded?.let { (at, index) -> if (at == stamp) return@withContext index }
        val index = if (stamp == 0L) null else runCatching { parse(f.readText()) }.getOrNull()
        RoonLog.i(AREA, if (index == null) "no usable list at ${f.path}" else "${index.size} local albums listed")
        loaded = stamp to index
        index
    }
}
