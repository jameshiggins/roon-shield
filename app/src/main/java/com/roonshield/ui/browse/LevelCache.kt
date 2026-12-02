package com.roonshield.ui.browse

import com.roonshield.roon.model.BrowseItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * What an item is, apart from where Roon currently files it. Roon's item keys are only good for
 * the browse they came from, so a remembered item is matched to its live self by this instead.
 */
internal fun BrowseItem.ident(): String = "${title.orEmpty()}|${subtitle.orEmpty()}|${imageKey.orEmpty()}"

/** A key per item for a lazy list that survives a level being re-read: the item's [ident], numbered
 *  where two items share one. */
internal fun stableKeys(items: List<BrowseItem>): List<String> {
    val seen = HashMap<String, Int>()
    return items.map { item ->
        val id = item.ident()
        val n = (seen[id] ?: 0) + 1
        seen[id] = n
        if (n == 1) id else "$id#$n"
    }
}

@Serializable
internal class LevelEntry(val stamp: String = "", val items: List<BrowseItem> = emptyList(), val keys: List<String> = emptyList())

/**
 * The last-seen contents of the top level of each screen, kept in memory and on disk so a screen
 * opens on what it showed last time instead of an empty page, while the level is read again from
 * the Core behind it (stale-while-revalidate). The item keys in a remembered level are dead: it is
 * for showing, and anything picked from it is looked up on the live level by [ident].
 */
internal object LevelCache {
    /** Where levels are kept between runs; set once at start-up. Without it, memory only. */
    @Volatile var dir: File? = null

    private val memory = ConcurrentHashMap<String, LevelEntry>()
    private val json = Json { ignoreUnknownKeys = true }

    /** The remembered level if it is already in memory: safe to call while composing. [stamp]
     *  must match the one it was stored with (a level that is only good for a day, say). */
    fun peek(id: String, stamp: String = ""): List<BrowseItem>? =
        memory[id]?.takeIf { it.stamp == stamp }?.items?.takeIf { it.isNotEmpty() }

    suspend fun level(id: String, stamp: String = ""): List<BrowseItem>? =
        entry(id)?.takeIf { it.stamp == stamp }?.items?.takeIf { it.isNotEmpty() }

    suspend fun putLevel(id: String, stamp: String, items: List<BrowseItem>) = put(id, LevelEntry(stamp, items = items))

    /** A remembered set of strings, by the same rules. */
    fun peekKeys(id: String): Set<String>? = memory[id]?.keySet

    suspend fun keys(id: String): Set<String>? = entry(id)?.keySet

    suspend fun putKeys(id: String, keys: Set<String>) = put(id, LevelEntry(keys = keys.toList()))

    private val sets = ConcurrentHashMap<LevelEntry, Set<String>>()
    private val LevelEntry.keySet: Set<String> get() = sets.getOrPut(this) { keys.toHashSet() }

    private suspend fun entry(id: String): LevelEntry? {
        memory[id]?.let { return it }
        val file = file(id) ?: return null
        val read = withContext(Dispatchers.IO) {
            runCatching { if (file.isFile) json.decodeFromString(LevelEntry.serializer(), file.readText()) else null }.getOrNull()
        } ?: return null
        return memory.putIfAbsent(id, read) ?: read
    }

    private suspend fun put(id: String, entry: LevelEntry) {
        memory[id]?.let { sets.remove(it) }
        memory[id] = entry
        val file = file(id) ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.writeText(json.encodeToString(LevelEntry.serializer(), entry))
                tmp.renameTo(file)
            }
        }
    }

    private fun file(id: String): File? = dir?.let { d ->
        File(d, MessageDigest.getInstance("SHA-1").digest(id.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")
    }
}
