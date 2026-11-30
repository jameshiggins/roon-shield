package com.roonshield.wiki

import com.roonshield.roon.RoonLog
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

/** When an album first came out and on which label(s), for the Now Playing details line. */
data class AlbumFacts(val released: String?, val labels: List<String>) {
    /** "Released February 14, 1972 · Reprise", or null when there's nothing to say. */
    val line: String?
        get() = listOfNotNull(released?.let { "Released $it" }, labels.takeIf { it.isNotEmpty() }?.joinToString(" / "))
            .takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/**
 * Release date + record label for the playing album. Roon's transport API gives only the three
 * display lines (no year, no label), so these come from Wikidata: the album's Wikipedia page (found
 * by [WikipediaService.albumInfo], shared with the info panel's lookup) links its Wikidata item,
 * whose "publication date" (P577) and "record label" (P264) claims are structured data.
 */
object AlbumFactsService {

    private val client = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = HashMap<String, AlbumFacts?>()

    private val months = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    suspend fun albumFacts(album: String, artist: String?): AlbumFacts? {
        val key = "$album|$artist"
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        val facts = runCatching { lookup(album, artist) }
            .onFailure { RoonLog.w(AREA, "lookup failed for $key: ${it.message}") }
            .getOrNull()
        synchronized(cache) { if (cache.size > 40) cache.clear(); cache[key] = facts }
        return facts
    }

    private suspend fun lookup(album: String, artist: String?): AlbumFacts? {
        val item = WikipediaService.albumInfo(album, artist)?.wikidataId ?: return null
        val claims = parseClaims(get(entities(item, "claims")), item) ?: return null
        val labelIds = labelIds(claims).take(2)
        val labels = if (labelIds.isEmpty()) emptyList() else parseLabels(get(entities(labelIds.joinToString("|"), "labels")), labelIds)
        return AlbumFacts(releaseDate(claims), labels).takeIf { it.line != null }
    }

    private fun entities(ids: String, props: String) = "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
        .addQueryParameter("action", "wbgetentities")
        .addQueryParameter("ids", ids)
        .addQueryParameter("props", props)
        .addQueryParameter("languages", "en")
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

    /** The earliest publication date (an album often lists reissues too), formatted to its precision:
     *  "February 14, 1972", "February 1972" or "1972". Pure; tested. */
    fun releaseDate(claims: JsonObject): String? {
        val dates = statements(claims, "P577").mapNotNull { st ->
            val v = value(st) ?: return@mapNotNull null
            val m = Regex("""^\+(\d{4})-(\d{2})-(\d{2})""").find(v["time"]?.jsonPrimitive?.content ?: "")
                ?: return@mapNotNull null
            val precision = v["precision"]?.jsonPrimitive?.content?.toIntOrNull() ?: 9
            val (y, mo, d) = m.destructured
            Triple("$y$mo$d", precision, Triple(y, mo.toInt(), d.toInt()))
        }
        val (_, precision, ymd) = dates.minByOrNull { it.first } ?: return null
        val (year, month, day) = ymd
        val monthName = months.getOrNull(month - 1)
        return when {
            precision >= 11 && monthName != null && day > 0 -> "$monthName $day, $year"
            precision == 10 && monthName != null -> "$monthName $year"
            else -> year
        }
    }

    /** Record label item ids (P264), preferred-rank first, in the order Wikidata lists them. Pure; tested. */
    fun labelIds(claims: JsonObject): List<String> =
        statements(claims, "P264")
            .sortedBy { if (it["rank"]?.jsonPrimitive?.content == "preferred") 0 else 1 }
            .mapNotNull { value(it)?.get("id")?.jsonPrimitive?.content }
            .distinct()

    /** English labels for [ids], keeping their order; ids without one are dropped. Pure; tested. */
    fun parseLabels(body: String, ids: List<String>): List<String> {
        val entities = runCatching { json.parseToJsonElement(body).jsonObject["entities"]!!.jsonObject }.getOrNull()
            ?: return emptyList()
        return ids.mapNotNull { id ->
            entities[id]?.jsonObject?.get("labels")?.jsonObject?.get("en")?.jsonObject?.get("value")?.jsonPrimitive?.content
        }
    }
}
