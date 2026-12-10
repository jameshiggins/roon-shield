package com.roonshield.wiki

import com.roonshield.roon.RoonLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

private const val AREA = "AlbumFacts"

/** The release facts of an album, as its Wikipedia article's infobox gives them. */
@kotlinx.serialization.Serializable
data class AlbumFacts(
    val released: String?,
    val labels: List<String>,
    val genres: List<String> = emptyList(),
    val producers: List<String> = emptyList(),
    val length: String? = null,
) {
    /** "Released February 14, 1972 · Reprise", or null when there's nothing to say. */
    val line: String?
        get() = listOfNotNull(released?.let { "Released $it" }, labels.takeIf { it.isNotEmpty() }?.joinToString(" / "))
            .takeIf { it.isNotEmpty() }?.joinToString(" · ")

    /** Everything known, as label / value pairs in reading order. */
    val rows: List<Pair<String, String>>
        get() = listOfNotNull(
            released?.let { "Released" to it },
            labels.takeIf { it.isNotEmpty() }?.let { "Label" to it.joinToString(", ") },
            genres.takeIf { it.isNotEmpty() }?.let { "Genre" to it.joinToString(", ") },
            producers.takeIf { it.isNotEmpty() }?.let { "Producer" to it.joinToString(", ") },
            length?.let { "Length" to it },
        )
}

/**
 * Release facts for an album, and who performed it. Roon's API gives only display lines (no year,
 * no label, no artist identity), so both are read off the album's Wikipedia page — the one
 * [WikipediaService.albumInfo] finds, so the facts always belong to the same record as the text
 * shown beside them:
 *  - the facts come from the article's infobox ([AlbumInfobox]);
 *  - the performer comes from the page's linked Wikidata item ("performer", P175), which is what
 *    lets the artist lookup land on the right act when a name is shared.
 */
object AlbumFactsService {

    private val client = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = HashMap<String, AlbumFacts?>()
    private val claimsCache = HashMap<String, JsonObject?>()

    suspend fun albumFacts(album: String, artist: String?): AlbumFacts? {
        val key = "$album|$artist"
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        // Only a completed lookup is remembered — a failed or cancelled one may try again.
        val facts = try {
            lookup(album, artist)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RoonLog.w(AREA, "lookup failed for $key: ${e.message}")
            return null
        }
        synchronized(cache) { if (cache.size > 300) cache.clear(); cache[key] = facts }
        return facts
    }

    private suspend fun lookup(album: String, artist: String?): AlbumFacts? {
        val page = WikipediaService.albumInfo(album, artist) ?: return null
        return factsFrom(AlbumInfobox.fields(WikipediaService.leadWikitext(page.title)), page.description)
            .takeIf { it.rows.isNotEmpty() }
    }

    /** Facts from an infobox's fields. A page with no usable release date still knows its year:
     *  the short description leads with it ("1971 studio album by…"). Pure; tested. */
    fun factsFrom(box: Map<String, String>, description: String?): AlbumFacts = AlbumFacts(
        released = AlbumInfobox.date(box["released"]) ?: description?.let { Regex("^(\\d{4})\\b").find(it)?.value },
        labels = AlbumInfobox.names(box["label"]).take(3),
        genres = AlbumInfobox.names(box["genre"]).take(4).map { it.replaceFirstChar(Char::uppercaseChar) },
        producers = AlbumInfobox.items(box["producer"]).take(3),
        length = AlbumInfobox.length(box["length"]),
    )

    /** An album's credited performer: its English name and, when it has one, its Wikipedia page. */
    data class Performer(val name: String, val wikiTitle: String?)

    /** Who Wikidata credits as the performer(s) (P175) of the album item [albumItem]. Throws on
     *  network failure, so the caller doesn't remember a blank. */
    suspend fun performers(albumItem: String): List<Performer> {
        val claims = claimsOf(albumItem) ?: return emptyList()
        val ids = performerIds(claims).take(6)
        if (ids.isEmpty()) return emptyList()
        return parsePerformers(get(entities(ids.joinToString("|"), "labels|sitelinks")), ids)
    }

    private suspend fun claimsOf(item: String): JsonObject? {
        synchronized(claimsCache) { if (claimsCache.containsKey(item)) return claimsCache[item] }
        val claims = parseClaims(get(entities(item, "claims")), item)
        synchronized(claimsCache) { if (claimsCache.size > 300) claimsCache.clear(); claimsCache[item] = claims }
        return claims
    }

    private fun entities(ids: String, props: String) = "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
        .addQueryParameter("action", "wbgetentities")
        .addQueryParameter("ids", ids)
        .addQueryParameter("props", props)
        .addQueryParameter("languages", "en")
        .addQueryParameter("sitefilter", "enwiki")
        .addQueryParameter("format", "json")
        .build().toString()

    private suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "RoonShield/0.1 (Android TV remote; personal use)")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
    }

    /** The `claims` object of entity [id] in a wbgetentities response. Pure; tested. */
    fun parseClaims(body: String, id: String): JsonObject? = runCatching {
        json.parseToJsonElement(body).jsonObject["entities"]!!.jsonObject[id]!!.jsonObject["claims"]!!.jsonObject
    }.getOrNull()

    private fun statements(claims: JsonObject, property: String): List<JsonObject> =
        claims[property]?.jsonArray?.map { it.jsonObject }?.filter { it["rank"]?.jsonPrimitive?.content != "deprecated" }
            .orEmpty()

    private fun value(statement: JsonObject): JsonObject? =
        statement["mainsnak"]?.jsonObject?.get("datavalue")?.jsonObject?.get("value") as? JsonObject

    /** Performer item ids (P175), preferred-rank first, in the order Wikidata lists them. Pure; tested. */
    fun performerIds(claims: JsonObject): List<String> =
        statements(claims, "P175")
            .sortedBy { if (it["rank"]?.jsonPrimitive?.content == "preferred") 0 else 1 }
            .mapNotNull { value(it)?.get("id")?.jsonPrimitive?.content }
            .distinct()

    /** Name + English Wikipedia page for each of [ids], keeping their order; ids with no English
     *  name are dropped. Pure; tested. */
    fun parsePerformers(body: String, ids: List<String>): List<Performer> {
        val entities = runCatching { json.parseToJsonElement(body).jsonObject["entities"]!!.jsonObject }.getOrNull()
            ?: return emptyList()
        return ids.mapNotNull { id ->
            val entity = entities[id]?.jsonObject ?: return@mapNotNull null
            val name = entity["labels"]?.jsonObject?.get("en")?.jsonObject?.get("value")?.jsonPrimitive?.content
                ?: return@mapNotNull null
            val page = entity["sitelinks"]?.jsonObject?.get("enwiki")?.jsonObject?.get("title")?.jsonPrimitive?.content
            Performer(name, page)
        }
    }
}
