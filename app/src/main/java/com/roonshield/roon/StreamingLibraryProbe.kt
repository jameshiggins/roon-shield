package com.roonshield.roon

import com.roonshield.roon.model.BrowseItem

private const val AREA = "LocalFilter"

/** Normalized identity for an album row ("title|artist"), used to match a library album against
 *  the streaming services' library lists. */
fun albumKey(item: BrowseItem): String =
    "${normalize(item.title)}|${normalize(item.subtitle)}"

private val SPACES = Regex("\\s+")

/** Roon marks artist names up as links in a streaming service's lists ("[[82810|David Bowie]]")
 *  and not in the library's own ("David Bowie"). Left in, no streaming album ever matched its
 *  library row, and the local filter let nearly everything through. */
private val LINK = Regex("""\[\[[^|\]]*\|([^\]]*)]]""")

private fun normalize(text: String?): String =
    text.orEmpty().replace(LINK, "$1").trim().lowercase().replace(SPACES, " ")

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
)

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
        for (svc in services) {
            // home() pops to root before each walk so the cursor is always in a known place.
            val fresh = session.home().items.firstOrNull { it.title == svc.title }
                ?: return failed("${svc.title} disappeared from Roon's browse list")
            val albums = collectServiceAlbums(fresh)
                ?: return failed("couldn't read the album list for ${svc.title}")
            out += albums
        }
        RoonLog.i(AREA, "collected ${out.size} streaming-library album keys")
        return StreamingAlbums(out, complete = true)
    }

    private fun failed(problem: String): StreamingAlbums {
        RoonLog.w(AREA, "local filter unavailable: $problem")
        return StreamingAlbums(emptySet(), complete = false, problem = problem)
    }

    /** Every album the user holds in this service, or null when no album list could be read in
     *  full. The albums sit either directly under the service or inside one or more
     *  "My Library" / "Your Favorites"-style nodes; all of them are read. */
    private suspend fun collectServiceAlbums(service: BrowseItem): Set<String>? {
        val page = session.open(service.itemKey ?: return null)
        RoonLog.i(AREA, "${service.title} children: ${page.items.map { it.title }}")
        val out = HashSet<String>()
        var lists = 0
        for (node in page.items.filter { StreamingNodes.isOwnAlbumsNode(it.title) }) {
            out += readAlbums(node) ?: return null
            lists++
        }
        for (libraryNode in page.items.filter { StreamingNodes.isLibraryNode(it.title) && !StreamingNodes.isOwnAlbumsNode(it.title) }) {
            val libPage = session.open(libraryNode.itemKey ?: continue)
            RoonLog.i(AREA, "${service.title} / ${libraryNode.title} children: ${libPage.items.map { it.title }}")
            for (node in libPage.items.filter { StreamingNodes.isAlbumsNode(it.title) }) {
                out += readAlbums(node) ?: return null
                lists++
            }
            session.pop()
        }
        return if (lists > 0) out else null
    }

    /** Pages through one album list and pops back to its parent. Null if it stopped short. */
    private suspend fun readAlbums(albumsNode: BrowseItem): Set<String>? {
        val page = session.open(albumsNode.itemKey ?: return null)
        // An error or a non-list reply carries a message and no rows; that is not an empty list.
        if (page.items.isEmpty() && page.message != null) return null
        val out = HashSet<String>()
        page.items.forEach { out += albumKey(it) }
        var offset = page.items.size
        val total = page.totalCount
        while (offset < total) {
            val window = session.page(offset, 200)
            if (window.isEmpty()) break
            window.forEach { out += albumKey(it) }
            offset += window.size
        }
        session.pop()
        RoonLog.i(AREA, "${albumsNode.title}: read $offset of $total albums")
        return if (offset >= total) out else null
    }
}
