package com.roonshield.wiki

import com.roonshield.roon.LocalAlbums
import com.roonshield.roon.RoonLog
import com.roonshield.roon.model.BrowseItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.util.concurrent.TimeUnit

private const val AREA = "BackCover"

/** MusicBrainz asks for no more than one request a second from a client. */
private const val MB_SPACING_MS = 1100L

/** How long "no back cover known" is believed before asking again: scans do get added. */
private const val MISS_DAYS = 30L

/** Discogs allows a signed-in client 60 requests a minute. */
private const val DISCOGS_SPACING_MS = 1100L

/** How many Discogs releases of an album are opened looking for a back cover, when the album's
 *  master entry has none. */
private const val DISCOGS_RELEASES = 3

/** Only a confident match will do: a wrong record's back cover is worse than none. */
private const val MIN_SCORE = 85

/**
 * Finds the back of an album's sleeve. Roon's Extension API serves one image per album — the
 * front — so backs come from the Cover Art Archive, by way of MusicBrainz: the album is matched to
 * its release group, and the earliest release in it that has a scan filed as "Back" supplies the
 * picture. Plenty of albums have none there, and for those Discogs is asked, if a token for it was
 * built in ([discogsToken]): Discogs has pictures of far more releases, but does not say which
 * picture is the back, so the first square picture after the front one is taken as it — which it
 * usually is. With neither, the answer is null, never a near miss on the album itself.
 *
 * For an album that is a file in the music folder none of that is needed: the PC has already done
 * the looking and had the result checked, and its answer is taken first ([LocalAlbums.Index.backFor]).
 *
 * Answers are kept on disk ([cacheDir]), misses included, so a record is looked up once.
 */
object BackCoverService {

    /** Where pictures and misses are kept; set once at start-up. Without it nothing is kept. */
    @Volatile var cacheDir: File? = null

    private val client = OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }
    private val musicBrainz = Mutex()
    private var lastAsked = 0L
    private val discogs = Mutex()
    private var lastAskedDiscogs = 0L

    /** A Discogs personal access token; blank means Discogs is not asked. Built in from
     *  `discogs.token` in local.properties. */
    @Volatile var discogsToken: String = runCatching { com.roonshield.BuildConfig.DISCOGS_TOKEN }.getOrDefault("")

    /** The back cover as image bytes (JPEG), or null when none is known. [artist] is Roon's
     *  artist line for the album ("A / B" allowed). */
    suspend fun backCover(album: String, artist: String?): ByteArray? = withContext(Dispatchers.IO) {
        val name = hash("$album|${artist.orEmpty()}")
        val picture = cacheDir?.let { File(it, "$name.jpg") }
        // Two kinds of miss: the archive alone had nothing (".none"), or Discogs was asked as well
        // and had nothing either (".none2"). The first stops being the last word once there is a
        // Discogs token to ask with.
        val archiveMiss = cacheDir?.let { File(it, "$name.none") }
        val miss = cacheDir?.let { File(it, "$name.none2") }
        fun fresh(f: File?) = f != null && f.exists() && System.currentTimeMillis() - f.lastModified() < TimeUnit.DAYS.toMillis(MISS_DAYS)
        val askDiscogs = discogsToken.isNotBlank()
        // First, the PC's word on it: it looks each album on file up ahead of time and has the
        // picture checked (that it is the back, and which way up), which nothing here can do.
        LocalAlbums.current()?.backFor(BrowseItem(title = album, subtitle = artist))?.let { checked ->
            if (checked.isEmpty()) return@withContext null
            val file = LocalAlbums.file?.parentFile?.let { File(File(it, "backcovers"), checked) }
            if (file != null && file.length() > 0) runCatching { file.readBytes() }.getOrNull()?.let { return@withContext it }
        }
        if (picture != null && picture.length() > 0) return@withContext runCatching { picture.readBytes() }.getOrNull()
        if (fresh(miss) || (!askDiscogs && fresh(archiveMiss))) return@withContext null
        try {
            val clean = WikipediaService.cleanTitle(album)
            val artists = WikipediaService.artistNames(artist)
            val bytes = (if (fresh(archiveMiss)) null else lookUp(clean, artists))
                ?: if (askDiscogs) lookUpDiscogs(clean, artists) else null
            runCatching {
                cacheDir?.mkdirs()
                if (bytes != null) picture?.writeBytes(bytes) else (if (askDiscogs) miss else archiveMiss)?.writeText("")
            }
            bytes
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not an answer either way (offline, rate-limited): ask again next time.
            RoonLog.w(AREA, "lookup failed for \"$album\": ${e.message}")
            null
        }
    }

    /** What the PC found of the inside of an album's case, as image bytes: the disc, and a
     *  booklet page or inner sleeve. Only for albums on file, and only what was found. */
    suspend fun inside(album: String, artist: String?): Pair<ByteArray?, ByteArray?> = withContext(Dispatchers.IO) {
        val (disc, booklet) = LocalAlbums.current()?.insideFor(BrowseItem(title = album, subtitle = artist)) ?: (null to null)
        val folder = LocalAlbums.file?.parentFile?.let { File(it, "backcovers") }
        fun read(name: String?) = name?.let { n -> folder?.let { File(it, n) } }?.takeIf { it.length() > 0 }?.let { runCatching { it.readBytes() }.getOrNull() }
        read(disc) to read(booklet)
    }

    /** Whether the PC's picture of that file name has arrived. The list can name a picture
     *  before it is here (the two are sent separately, and a send can fail part way), and a
     *  picture that is not here is not one to offer. */
    fun has(name: String): Boolean =
        LocalAlbums.file?.parentFile?.let { File(File(it, "backcovers"), name) }?.let { it.length() > 0 } == true

    /** One of the PC's pictures by its file name (a booklet page, say), as image bytes. */
    suspend fun picture(name: String): ByteArray? = withContext(Dispatchers.IO) {
        LocalAlbums.file?.parentFile?.let { File(File(it, "backcovers"), name) }?.takeIf { it.length() > 0 }?.let { runCatching { it.readBytes() }.getOrNull() }
    }

    private suspend fun lookUp(clean: String, artists: List<String>): ByteArray? {
        val group = pickGroup(askMusicBrainz("release-group/", "query" to groupQuery(clean, artists.firstOrNull()), "limit" to "8"), clean, artists)
            ?: return null
        val release = pickRelease(askMusicBrainz("release", "release-group" to group, "limit" to "100")) ?: return null
        // 500px: the size of the sleeve on screen. The archive answers 404 if the scan has gone.
        return fetch("https://coverartarchive.org/release/$release/back-500")
    }

    /** The back cover from Discogs: off the album's master entry if it has one with pictures,
     *  else off the first few releases of it that do. */
    internal suspend fun lookUpDiscogs(album: String, artists: List<String>): ByteArray? {
        val artist = artists.firstOrNull()?.takeUnless(::isVarious)
        suspend fun search(type: String) = askDiscogs(
            "database/search",
            *listOfNotNull("type" to type, "release_title" to album, artist?.let { "artist" to it }, "per_page" to "15").toTypedArray(),
        )
        pickDiscogsResults(search("master"), album, artists).firstOrNull()
            ?.let { pickBackImage(askDiscogs("masters/$it")) }
            ?.let { return fetch(it) }
        for (id in pickDiscogsResults(search("release"), album, artists).take(DISCOGS_RELEASES)) {
            pickBackImage(askDiscogs("releases/$id"))?.let { return fetch(it) }
        }
        return null
    }

    /** The ids of the search results that are this album: Discogs titles them "Artist - Album",
     *  with a number in brackets or a star after a name it has had to tell apart from another. */
    fun pickDiscogsResults(body: String, album: String, artists: List<String>): List<String> = runCatching {
        val wanted = norm(album)
        val by = artists.filterNot(::isVarious).map(::norm)
        json.parseToJsonElement(body).jsonObject["results"]?.jsonArray.orEmpty()
            .map { it.jsonObject }
            .filter { result ->
                val full = result.text("title") ?: return@filter false
                val credit = norm(full.substringBefore(" - ", "").replace(DISCOGS_MARK, ""))
                val title = norm(full.substringAfter(" - "))
                title == wanted && (by.isEmpty() || by.any { it == credit || it in credit || (credit.isNotEmpty() && credit in it) })
            }
            .mapNotNull { it["id"]?.jsonPrimitive?.content }
    }.getOrDefault(emptyList())

    /** The address of what is most likely the back cover among an entry's pictures: the first one
     *  after the front ("secondary") that is about square. Labels and inner sleeves are square too
     *  and may come first, so this is a good guess and no more. */
    fun pickBackImage(body: String): String? = runCatching {
        json.parseToJsonElement(body).jsonObject["images"]?.jsonArray.orEmpty()
            .map { it.jsonObject }
            .firstOrNull { image ->
                val w = image["width"]?.jsonPrimitive?.intOrNull ?: 0
                val h = image["height"]?.jsonPrimitive?.intOrNull ?: 0
                image.text("type") == "secondary" && !image.text("uri").isNullOrBlank() &&
                    (w == 0 || h == 0 || w.toFloat() / h in 0.87f..1.15f)
            }?.text("uri")
    }.getOrNull()

    private val DISCOGS_MARK = Regex("\\s*\\(\\d+\\)|\\*")

    /** One Discogs API request, spaced out from the last and signed with the token. */
    private suspend fun askDiscogs(path: String, vararg params: Pair<String, String>): String = discogs.withLock {
        val wait = lastAskedDiscogs + DISCOGS_SPACING_MS - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        try {
            val url = "https://api.discogs.com/$path".toHttpUrl().newBuilder().apply {
                params.forEach { (k, v) -> addQueryParameter(k, v) }
            }.build()
            String(fetch(url.toString(), "Discogs token=$discogsToken") ?: ByteArray(0))
        } finally {
            lastAskedDiscogs = System.currentTimeMillis()
        }
    }

    /** The search for an album's release group; phrases are quoted, so Lucene syntax in a title
     *  (colons, brackets) is harmless once the quotes themselves are out. */
    fun groupQuery(album: String, artist: String?): String {
        fun phrase(s: String) = "\"" + s.replace("\"", " ").replace("\\", " ").trim() + "\""
        val title = "releasegroup:${phrase(album)}"
        return if (artist == null || isVarious(artist)) title else "$title AND artist:${phrase(artist)}"
    }

    /** The id of the release group that is this album: titled the same, credited to one of
     *  [artists] (when there are any to go by), and a match MusicBrainz itself is sure of. */
    fun pickGroup(body: String, album: String, artists: List<String>): String? = runCatching {
        val wanted = norm(album)
        val by = artists.filterNot(::isVarious).map(::norm)
        json.parseToJsonElement(body).jsonObject["release-groups"]?.jsonArray.orEmpty()
            .map { it.jsonObject }
            .firstOrNull { group ->
                val credits = group["artist-credit"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject.text("name")?.let(::norm) }
                (group["score"]?.jsonPrimitive?.intOrNull ?: 0) >= MIN_SCORE &&
                    group.text("title")?.let(::norm) == wanted &&
                    (by.isEmpty() || credits.any { credit -> by.any { it == credit || it in credit || credit in it } })
            }?.text("id")
    }.getOrNull()

    /** The id of the earliest release in a group's listing that has a back cover filed. */
    fun pickRelease(body: String): String? = runCatching {
        json.parseToJsonElement(body).jsonObject["releases"]?.jsonArray.orEmpty()
            .map { it.jsonObject }
            .filter { it["cover-art-archive"]?.jsonObject?.get("back")?.jsonPrimitive?.booleanOrNull == true }
            // Undated releases last: "9999" sorts after any year.
            .minByOrNull { it.text("date")?.takeIf(String::isNotBlank) ?: "9999" }
            ?.text("id")
    }.getOrNull()

    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.takeIf { it.isString }?.content

    private fun isVarious(name: String) = norm(name).let { it == "various artists" || it == "various" }

    /** Lower-cased, accents folded, punctuation dropped: "Sigur Rós" and "sigur ros" agree. */
    private fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    private fun hash(s: String) =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** One MusicBrainz request, spaced out from the last. */
    private suspend fun askMusicBrainz(path: String, vararg params: Pair<String, String>): String = musicBrainz.withLock {
        val wait = lastAsked + MB_SPACING_MS - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        try {
            val url = "https://musicbrainz.org/ws/2/$path".toHttpUrl().newBuilder().apply {
                params.forEach { (k, v) -> addQueryParameter(k, v) }
                addQueryParameter("fmt", "json")
            }.build()
            String(fetch(url.toString()) ?: ByteArray(0))
        } finally {
            lastAsked = System.currentTimeMillis()
        }
    }

    /** The body of [url]; null for "not found", an exception for anything else that isn't OK. */
    private fun fetch(url: String, authorization: String? = null): ByteArray? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "RoonShield/0.1 (Android TV remote; personal use)")
            .apply { if (authorization != null) header("Authorization", authorization) }
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            return response.body?.bytes()
        }
    }
}
