package com.roonshield.wiki

import com.roonshield.roon.RoonLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.Normalizer
import java.util.concurrent.TimeUnit

private const val AREA = "Wiki"

/** [wikidataId] is the page's linked Wikidata item (e.g. "Q537983"), when it has one;
 *  [description] is Wikipedia's one-line short description ("1971 studio album by J. J. Cale"). */
@kotlinx.serialization.Serializable
data class WikiEntry(
    val title: String,
    val extract: String,
    val wikidataId: String? = null,
    val description: String? = null,
)

/** What a Wikipedia page is about, as far as the info panels care. */
enum class WikiKind { Album, Artist, Song, Other }

/**
 * Fetches album / artist write-ups from Wikipedia. Roon's public Extension API exposes none of the
 * native app's review/bio text, so Wikipedia is the best available source.
 *
 * A page is only ever shown as what it is: every candidate is classified ([kindOf]) from its short
 * description and opening sentence, so an album lookup can't come back with the artist's biography
 * (or a different record, or a song of the same name) and an artist lookup can't come back with
 * one of their albums. When nothing passes, the answer is "no entry" rather than a near miss.
 *
 * An artist is resolved through the album where possible: the album's Wikidata item names its
 * performer, which settles namesakes (which "Bill Evans", which "Nirvana") the name alone can't.
 */
object WikipediaService {

    private val client = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = HashMap<String, WikiEntry?>()

    /** The album's own page, or null. [artist] is Roon's artist line for it ("A / B" allowed). */
    suspend fun albumInfo(album: String, artist: String?): WikiEntry? = cached("album|$album|$artist") {
        val clean = cleanTitle(album)
        val artists = artistNames(artist).filterNot(::isVarious)
        val quoted = clean.replace("\"", " ")
        val guesses = artists.take(2).map { "$clean ($it album)" } +
            listOf("$clean (album)", "$clean (EP)", "$clean (soundtrack)", clean)
        byTitles(guesses).firstOrNull { isAlbumPage(it, clean, artists, matchTitle = false) }
            ?: search("intitle:\"$quoted\" hastemplate:\"Infobox album\"")
                .firstOrNull { isAlbumPage(it, clean, artists, matchTitle = true) }
            ?: search(listOfNotNull(clean, artists.firstOrNull(), "album").joinToString(" "))
                .firstOrNull { isAlbumPage(it, clean, artists, matchTitle = true) }
    }

    /** The artist's own page, or null. Pass the [album] they're credited on (and its artist line,
     *  [albumArtist]) whenever it's known — that is what tells namesakes apart. */
    suspend fun artistInfo(artist: String, album: String? = null, albumArtist: String? = null): WikiEntry? {
        if (isVarious(artist)) return null
        if (album != null) {
            cached("artist|$artist|on|$album") { viaAlbum(artist, album, albumArtist ?: artist) }?.let { return it }
        }
        return cached("artist|$artist") { byName(artist) }
    }

    /** Album page -> its Wikidata performer -> that performer's Wikipedia page. */
    private suspend fun viaAlbum(artist: String, album: String, albumArtist: String): WikiEntry? {
        val item = albumInfo(album, albumArtist)?.wikidataId ?: return null
        val title = AlbumFactsService.performers(item)
            .firstOrNull { nameMatches(it.name, artist) || it.wikiTitle?.let { t -> nameMatches(baseTitle(t), artist) } == true }
            ?.wikiTitle ?: return null
        return byTitles(listOf(title)).firstOrNull { kindOf(it) != WikiKind.Album && kindOf(it) != WikiKind.Song }
    }

    private suspend fun byName(artist: String): WikiEntry? {
        val quoted = artist.replace("\"", " ")
        val guesses = listOf(artist, "$artist (band)", "$artist (musician)", "$artist (singer)", "$artist (group)", "$artist (composer)")
        return byTitles(guesses).firstOrNull { kindOf(it) == WikiKind.Artist }
            ?: search("intitle:\"$quoted\" hastemplate:\"Infobox musical artist\"").firstOrNull { isArtistPage(it, artist) }
            ?: search("$artist musician").firstOrNull { isArtistPage(it, artist) }
    }

    // ---- Classification (pure; tested) ----------------------------------------------------------

    private val albumWords = Regex("(?i:\\b(?:albums?|soundtrack|mixtape|box set|cast recording)\\b)|\\bEPs?\\b")
    private val songWords = Regex("(?i)\\b(?:song|single|composition|instrumental)\\b")
    private val artistWords = Regex(
        "(?i)\\b(?:band|musician|singer|songwriter|rapper|composer|guitarist|pianist|drummer|bassist|saxophonist|" +
            "trumpeter|violinist|cellist|vocalist|DJ|disc jockey|orchestra|choir|conductor|organist|keyboardist|" +
            "flautist|flutist|harpist|percussionist|instrumentalist|bandleader|soprano|tenor|baritone|contralto|" +
            "record producer|clarinetist|trombonist|vibraphonist|fiddler|lutenist|harpsichordist|accordionist|" +
            "supergroup|girl group|vocal group|musical group|music group|rock group|pop group|hip hop group|" +
            "duo|trio|quartet|quintet|sextet|ensemble)\\b",
    )
    private val listWords = Regex("(?i)\\b(?:discography|videography|filmography)\\b")
    private val otherWords = Regex(
        "(?i)\\b(?:film|movie|television|novel|book|tour|festival|magazine|video game|record label|genre)\\b",
    )

    /** What [entry] is about. The short description decides when it says anything ("1971 studio
     *  album by J. J. Cale", "English rock band"); otherwise the opening sentence does. Within a
     *  text the earliest telling word wins, which is what separates "…album by the band X" (an
     *  album) from "…band whose debut album…" (an artist). */
    fun kindOf(entry: WikiEntry): WikiKind {
        if (listWords.containsMatchIn(entry.title)) return WikiKind.Other
        // The opening sentence starts by naming the page; a title like "…Lonely Hearts Club Band"
        // must not be read as the description of a band.
        val name = baseTitle(entry.title)
        val opening = firstSentence(entry.extract).let { if (it.startsWith(name, ignoreCase = true)) it.substring(name.length) else it }
        for (text in listOfNotNull(entry.description, opening)) {
            if (listWords.containsMatchIn(text)) return WikiKind.Other
            val first = listOf(
                albumWords.find(text)?.range?.first to WikiKind.Album,
                songWords.find(text)?.range?.first to WikiKind.Song,
                artistWords.find(text)?.range?.first to WikiKind.Artist,
            ).filter { it.first != null }.minByOrNull { it.first!! }
            if (first != null) return first.second
            if (otherWords.containsMatchIn(text)) return WikiKind.Other
        }
        return WikiKind.Other
    }

    /** An album page for this record: an album at all, crediting one of [artists] (when any are
     *  known), and — for search hits, which can be any record by them — carrying its title. */
    fun isAlbumPage(entry: WikiEntry, album: String, artists: List<String>, matchTitle: Boolean): Boolean =
        kindOf(entry) == WikiKind.Album &&
            (artists.isEmpty() || artists.any { mentions(entry, it) }) &&
            (!matchTitle || titleMatches(entry.title, album))

    /** An artist page whose title is this artist's name (search hits only — exact-title lookups
     *  already carry the name, possibly through a redirect to a different spelling). */
    fun isArtistPage(entry: WikiEntry, artist: String): Boolean =
        kindOf(entry) == WikiKind.Artist && nameMatches(baseTitle(entry.title), artist)

    /** Roon joins several artists as "A / B"; older lines also use "feat." and ";". */
    fun artistNames(line: String?): List<String> =
        line?.split(" / ", " feat. ", "; ")?.map { it.trim() }?.filter { it.isNotBlank() }?.distinct()
            ?: emptyList()

    private fun isVarious(name: String) = norm(name).let { it == "various artists" || it == "various" }

    private val sentenceEnd = Regex("(?<=[a-z0-9)\"'])\\.\\s")

    /** Up to the first full stop that isn't an initial or an early abbreviation ("Sgt. Pepper's"). */
    private fun firstSentence(extract: String): String =
        sentenceEnd.findAll(extract).firstOrNull { it.range.first >= 40 }
            ?.let { extract.substring(0, it.range.first + 1) } ?: extract.take(400)

    /** Page title without its disambiguating suffix: "Naturally (J. J. Cale album)" -> "Naturally". */
    private fun baseTitle(title: String): String = title.replace(Regex("\\s*\\([^)]*\\)\\s*$"), "")

    private val marks = Regex("\\p{Mn}+")

    /** Comparison form: accents folded, punctuation and case gone, a leading "the" dropped. */
    private fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "").lowercase()
            .replace("&", " and ").replace(Regex("[^a-z0-9]+"), " ").trim()
            .removePrefix("the ")

    private fun containsWords(haystack: String, needle: String) = needle.isNotEmpty() && " $haystack ".contains(" $needle ")

    /** Same name, give or take an ensemble suffix: "Miles Davis Quintet" is Miles Davis. */
    private fun nameMatches(a: String, b: String): Boolean {
        val x = norm(a); val y = norm(b)
        if (x.isEmpty() || y.isEmpty()) return false
        if (x == y) return true
        val (short, long) = if (x.length <= y.length) x to y else y to x
        return short.length >= 5 && containsWords(long, short)
    }

    private val joiners = Regex("(?i)\\s+(?:&|and|with)\\s+|,\\s+")

    /** True when the page credits [artist] up front: the whole name, any one act of a joint
     *  billing ("Bob Dylan & The Band"), or the name without an ensemble suffix ("Miles Davis
     *  Quintet" on a page that says Miles Davis). */
    private fun mentions(entry: WikiEntry, artist: String): Boolean {
        val hay = norm(listOfNotNull(entry.title, entry.description, entry.extract.take(700)).joinToString(" "))
        val acts = artist.split(joiners).map(::norm).filter { it.length >= 5 }
        return (listOf(norm(artist)) + acts).distinct().any { name ->
            containsWords(hay, name) ||
                (name.count { it == ' ' } >= 2 && containsWords(hay, name.substringBeforeLast(' ')))
        }
    }

    /** The page is titled after [album], allowing one to carry a subtitle the other lacks. */
    private fun titleMatches(pageTitle: String, album: String): Boolean {
        val p = norm(baseTitle(pageTitle)); val a = norm(cleanTitle(album))
        if (p.isEmpty() || a.isEmpty()) return false
        if (p == a) return true
        val (short, long) = if (p.length <= a.length) p to a else a to p
        return short.length >= 8 && long.startsWith("$short ")
    }

    private val noiseWords =
        Regex("(?i)\\b(remaster(ed)?|deluxe|edition|expanded|anniversary|bonus|reissue|digital|mono|stereo|version|remix(es)?)\\b")

    /** Strips release-noise qualifiers so lookups use the canonical album name:
     *  "Tour De France (2009 Digital Remaster; 2009 Remaster)" -> "Tour De France". Parenthesized
     *  segments that don't look like noise (real subtitles) are kept. Pure; tested. */
    fun cleanTitle(raw: String): String {
        val stripped = Regex("\\s*[\\[(]([^)\\]]*)[)\\]]").replace(raw) { m ->
            val inner = m.groupValues[1].trim()
            if (noiseWords.containsMatchIn(inner) || Regex("^(19|20)\\d{2}$").matches(inner)) "" else m.value
        }
        return stripped.replace(Regex("\\s{2,}"), " ").trim().trimEnd('-', '–').trim()
            .ifBlank { raw.trim() }
    }

    // ---- Fetching -------------------------------------------------------------------------------

    /** Only a completed lookup is remembered. A failed or cancelled one (the reader moved on, the
     *  network blipped) must be free to try again, not stick as "no entry" for the session. */
    private suspend fun cached(key: String, fetch: suspend () -> WikiEntry?): WikiEntry? {
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        val entry = try {
            fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RoonLog.w(AREA, "lookup failed for $key: ${e.message}")
            return null
        }
        synchronized(cache) { if (cache.size > 300) cache.clear(); cache[key] = entry }
        return entry
    }

    /** The pages behind [titles] (redirects followed), in the order asked — one request. */
    private suspend fun byTitles(titles: List<String>): List<WikiEntry> {
        val asked = titles.map { it.replace('|', ' ') }.distinct()
        val url = api().addQueryParameter("titles", asked.joinToString("|")).build()
        return resolveTitles(fetch(url.toString()), asked)
    }

    private suspend fun search(query: String): List<WikiEntry> {
        val url = api()
            .addQueryParameter("generator", "search")
            .addQueryParameter("gsrsearch", query)
            .addQueryParameter("gsrlimit", "5")
            .build()
        return parseEntries(fetch(url.toString()))
    }

    /** The wikitext of a page's lead section — where an album's infobox lives. Throws on failure. */
    suspend fun leadWikitext(title: String): String {
        val url = "https://en.wikipedia.org/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "query")
            .addQueryParameter("prop", "revisions")
            .addQueryParameter("rvprop", "content")
            .addQueryParameter("rvslots", "main")
            .addQueryParameter("rvsection", "0")
            .addQueryParameter("redirects", "1")
            .addQueryParameter("format", "json")
            .addQueryParameter("formatversion", "2")
            .addQueryParameter("titles", title)
            .build()
        return parseWikitext(fetch(url.toString()))
    }

    /** The page text out of a `prop=revisions` (formatversion 2) response; "" if absent. Pure; tested. */
    fun parseWikitext(body: String): String = runCatching {
        json.parseToJsonElement(body).jsonObject["query"]!!.jsonObject["pages"]!!.jsonArray[0]
            .jsonObject["revisions"]!!.jsonArray[0].jsonObject["slots"]!!.jsonObject["main"]!!
            .jsonObject["content"]!!.jsonPrimitive.content
    }.getOrDefault("")

    private fun api() = "https://en.wikipedia.org/w/api.php".toHttpUrl().newBuilder()
        .addQueryParameter("action", "query")
        .addQueryParameter("prop", "extracts|pageprops|description")
        .addQueryParameter("exintro", "1")
        .addQueryParameter("explaintext", "1")
        .addQueryParameter("exlimit", "20")
        .addQueryParameter("redirects", "1")
        .addQueryParameter("format", "json")

    private suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "RoonShield/0.1 (Android TV remote; personal use)")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
    }

    /** Non-missing, non-disambiguation pages with usable extracts, in search-rank order (the
     *  `pages` map is unordered; generator=search stamps each page with an `index`). Pure; tested. */
    fun parseEntries(body: String): List<WikiEntry> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val pages = root["query"]?.jsonObject?.get("pages")?.jsonObject ?: return emptyList()
        val out = ArrayList<Pair<Int, WikiEntry>>()
        for ((id, page) in pages) {
            if (id == "-1") continue
            val obj = page.jsonObject
            val props = obj["pageprops"]?.jsonObject
            if (props?.containsKey("disambiguation") == true) continue
            val title = obj["title"]?.jsonPrimitive?.content ?: continue
            val extract = obj["extract"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (extract.length < 40 || extract.contains("may refer to", ignoreCase = true)) continue
            val rank = obj["index"]?.jsonPrimitive?.content?.toIntOrNull() ?: Int.MAX_VALUE
            val wikidataId = props?.get("wikibase_item")?.jsonPrimitive?.content
            val description = obj["description"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() }
            out += rank to WikiEntry(title = title, extract = extract, wikidataId = wikidataId, description = description)
        }
        return out.sortedBy { it.first }.map { it.second }
    }

    fun parseEntry(body: String): WikiEntry? = parseEntries(body).firstOrNull()

    /** The usable pages a multi-title query came back with, in the order the titles were asked.
     *  The response lists pages unordered, with the hops it took (title normalisation, redirects)
     *  alongside, so each asked title is walked through those to its page. Pure; tested. */
    fun resolveTitles(body: String, asked: List<String>): List<WikiEntry> {
        val query = runCatching { json.parseToJsonElement(body).jsonObject["query"]?.jsonObject }.getOrNull()
            ?: return emptyList()
        val hops = HashMap<String, String>()
        for (kind in listOf("normalized", "redirects")) {
            query[kind]?.jsonArray?.forEach { hop ->
                val from = hop.jsonObject["from"]?.jsonPrimitive?.content
                val to = hop.jsonObject["to"]?.jsonPrimitive?.content
                if (from != null && to != null) hops[from] = to
            }
        }
        val byTitle = parseEntries(body).associateBy { it.title }
        return asked.mapNotNull { title ->
            var t = title
            repeat(4) { t = hops[t] ?: t }
            byTitle[t]
        }.distinct()
    }
}
