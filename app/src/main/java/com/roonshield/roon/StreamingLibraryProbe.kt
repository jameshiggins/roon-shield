package com.roonshield.roon

import com.roonshield.roon.model.BrowseItem

private const val AREA = "LocalFilter"

/** Normalized identity for an album row ("title|artist"), used to match a library album against
 *  the streaming services' library lists. */
fun albumKey(item: BrowseItem): String =
    "${normalize(item.title)}|${normalize(item.subtitle)}"

private val SPACES = Regex("\\s+")
private fun normalize(text: String?): String = text.orEmpty().trim().lowercase().replace(SPACES, " ")

/**
 * The albums that came into the library from a streaming service, plus whether that list can be
 * trusted. Anything that needs "local library only" must check [complete] first: an incomplete
 * list means some streaming albums would slip through as local.
 */
data class StreamingAlbums(
    val keys: Set<String>,
    val complete: Boolean,
    /** Why the list is incomplete, in words fit to show on screen. Null when [complete]. */
    val problem: String? = null,
    /** The linked services that were read, e.g. ["TIDAL"]. */
    val services: List<String> = emptyList(),
    /** How many streaming albums were read across [services]. */
    val albumCount: Int = 0,
) {
    /** One line for the screen saying what the local filter did, so it can be checked by eye. */
    val summary: String
        get() = when {
            !complete -> "Local filter unavailable"
            services.isEmpty() -> "Local only · no streaming service linked"
            else -> "Local only · $albumCount ${services.joinToString(" + ")} albums hidden"
        }
}

/** Every way [item] can be recognised as the same album in another list: by title and artist, and
 *  by cover art (Roon serves the same image key for the same album wherever it is listed). */
fun albumIdentities(item: BrowseItem): List<String> =
    listOfNotNull(albumKey(item), item.imageKey?.takeIf { it.isNotBlank() }?.let { "img:$it" })

/** True when [item] is one of the streaming albums in [keys]. */
fun isStreamingAlbum(item: BrowseItem, keys: Set<String>): Boolean =
    keys.isNotEmpty() && albumIdentities(item).any { it in keys }

/** Title matching for the streaming-service part of Roon's browse tree. Pure, so it is testable. */
object StreamingNodes {
    fun isService(title: String?): Boolean {
        val t = title?.trim() ?: return false
        return SERVICES.any { t.equals(it, ignoreCase = true) }
    }

    /** A "My TIDAL" / "Your Favorites" / "My Library" style node that holds the user's own picks. */
    fun isLibraryNode(title: String?): Boolean {
        val t = title?.trim()?.lowercase() ?: return false
        return "library" in t || "favorite" in t || "favourite" in t || "purchase" in t || t.startsWith("my ")
    }

    /** An album list sitting directly under the service. Strict, so editorial lists such as
     *  "New Albums" are not mistaken for the user's own albums. */
    fun isOwnAlbumsNode(title: String?): Boolean {
        val t = title?.trim()?.lowercase() ?: return false
        return t == "albums" || t == "my albums" || t == "favorite albums" || t == "favourite albums"
    }

    /** An album list inside a library node, where everything belongs to the user. */
    fun isAlbumsNode(title: String?): Boolean = title?.contains("album", ignoreCase = true) == true

    private val SERVICES = listOf("TIDAL", "Qobuz", "KKBOX")
}

/**
 * Walks the generic `browse` hierarchy to collect the albums that live in a linked streaming
 * service's library (TIDAL / Qobuz), so Home and the Albums tab can exclude them and show only
 * albums from the local library. Roon's public API has no storage-location focus, so this is the
 * only way to tell local from streaming.
 *
 * It reports honestly when it could not read a service's albums ([StreamingAlbums.complete] is
 * false) instead of quietly returning nothing, which used to let every streaming album through.
 */
class StreamingLibraryProbe(private val repo: RoonRepository) {

    private val session = BrowseSession(repo, key = "streaming-probe", hierarchy = "browse")

    suspend fun collect(): StreamingAlbums {
        val root = session.home()
        RoonLog.i(AREA, "browse root: ${root.items.map { it.title }}")
        if (root.items.isEmpty()) return failed("Roon's browse list didn't load")
        val services = root.items.filter { StreamingNodes.isService(it.title) }
        if (services.isEmpty()) {
            RoonLog.i(AREA, "no streaming services linked — the library is local-only already")
            return StreamingAlbums(emptySet(), complete = true)
        }
        val out = HashSet<String>()
        var count = 0
        for (svc in services) {
            // home() pops to root before each walk so the cursor is always in a known place.
            val fresh = session.home().items.firstOrNull { it.title == svc.title }
                ?: return failed("${svc.title} disappeared from Roon's browse list")
            val page = session.open(fresh.itemKey ?: return failed("couldn't open ${svc.title}"))
            val found = Found()
            if (!walk(page, "${svc.title}", depth = 0, insideLibrary = false, found = found) || found.lists == 0) {
                return failed("couldn't read the album list for ${svc.title}")
            }
            out += found.keys
            count += found.albums
        }
        RoonLog.i(AREA, "collected $count streaming-library albums (${out.size} keys)")
        return StreamingAlbums(out, complete = true, services = services.mapNotNull { it.title }, albumCount = count)
    }

    private fun failed(problem: String): StreamingAlbums {
        RoonLog.w(AREA, "local filter unavailable: $problem")
        return StreamingAlbums(emptySet(), complete = false, problem = problem)
    }

    private class Found { val keys = HashSet<String>(); var lists = 0; var albums = 0 }

    /** Reads every album list the user holds under [page]. The lists sit either directly under the
     *  service or a level or two down inside "My Library" / "Your Favorites"-style nodes; all of
     *  them are read. Returns false if any list could not be read in full. */
    private suspend fun walk(page: BrowsePage, path: String, depth: Int, insideLibrary: Boolean, found: Found): Boolean {
        RoonLog.i(AREA, "$path children: ${page.items.map { it.title }}")
        for (node in page.items) {
            val isAlbums = StreamingNodes.isOwnAlbumsNode(node.title) || (insideLibrary && StreamingNodes.isAlbumsNode(node.title))
            if (isAlbums) {
                val read = readAlbums(node) ?: return false
                found.keys += read; found.lists++; found.albums += read.count { !it.startsWith("img:") }
            } else if (depth < MAX_DEPTH && StreamingNodes.isLibraryNode(node.title)) {
                val child = session.open(node.itemKey ?: continue)
                if (child.items.isEmpty()) { if (child.message == null) session.pop(); continue }
                val ok = walk(child, "$path / ${node.title}", depth + 1, insideLibrary = true, found = found)
                session.pop()
                if (!ok) return false
            }
        }
        return true
    }

    /** Pages through one album list and pops back to its parent. Null if it stopped short. */
    private suspend fun readAlbums(albumsNode: BrowseItem): Set<String>? {
        val page = session.open(albumsNode.itemKey ?: return null)
        // An error or a non-list reply carries a message and no rows; that is not an empty list.
        if (page.items.isEmpty() && page.message != null) return null
        val out = HashSet<String>()
        page.items.forEach { out += albumIdentities(it) }
        var offset = page.items.size
        val total = page.totalCount
        while (offset < total) {
            val window = session.page(offset, 200)
            if (window.isEmpty()) break
            window.forEach { out += albumIdentities(it) }
            offset += window.size
        }
        session.pop()
        RoonLog.i(AREA, "${albumsNode.title}: read $offset of $total albums")
        return if (offset >= total) out else null
    }

    private companion object {
        /** How far below a service to look for library nodes. */
        const val MAX_DEPTH = 2
    }
}
