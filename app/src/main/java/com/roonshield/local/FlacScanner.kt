package com.roonshield.local

import java.io.InputStream

/** A file or folder on the music storage. Lets the scanner run over SMB or a plain folder alike. */
interface StorageNode {
    val name: String
    val isDirectory: Boolean
    val lastModified: Long
    fun children(): List<StorageNode>
    fun open(): InputStream
}

/**
 * Walks the music storage and returns one [LocalAlbum] per folder that holds FLAC files. Album and
 * artist come from the tags of one file in the folder, falling back to the folder names.
 */
class FlacScanner(
    /** Folders from the previous scan, by path. An unchanged folder is reused without reading tags. */
    private val known: Map<String, LocalAlbum> = emptyMap(),
    private val onProgress: (albumsFound: Int) -> Unit = {},
    private val isCancelled: () -> Boolean = { false },
) {
    private val found = ArrayList<LocalAlbum>()

    fun scan(root: StorageNode): List<LocalAlbum> {
        found.clear()
        walk(root, path = "", parentName = "", depth = 0)
        return found.toList()
    }

    private fun walk(dir: StorageNode, path: String, parentName: String, depth: Int) {
        if (isCancelled() || depth > MAX_DEPTH) return
        // One unreadable folder must not sink the whole scan.
        val entries = runCatching { dir.children() }.getOrNull() ?: return
        val flacs = entries.filter { !it.isDirectory && it.name.endsWith(".flac", ignoreCase = true) && !it.name.startsWith("._") }
        if (flacs.isNotEmpty()) {
            val cached = known[path]?.takeIf { it.modified == dir.lastModified && dir.lastModified != 0L }
            found += cached ?: describe(dir, path, parentName, flacs.minBy { it.name })
            onProgress(found.size)
        }
        entries.filter { it.isDirectory && !it.name.startsWith(".") && !it.name.startsWith("$") && !it.name.startsWith("@") }
            .sortedBy { it.name }
            .forEach { walk(it, if (path.isEmpty()) it.name else "$path/${it.name}", dir.name, depth + 1) }
    }

    private fun describe(dir: StorageNode, path: String, parentName: String, sample: StorageNode): LocalAlbum {
        val tags = runCatching { sample.open().use { FlacTags.read(it) } }.getOrNull().orEmpty()
        val discFolder = AlbumNames.isDiscFolder(dir.name)
        val folderAlbum = if (discFolder) parentName else dir.name
        // With a disc folder the parent is the album, so the artist folder is unknown.
        val folderArtist = if (discFolder) "" else parentName
        return LocalAlbum(
            title = tags["ALBUM"] ?: folderAlbum,
            artist = tags["ALBUMARTIST"] ?: tags["ALBUM ARTIST"] ?: tags["ARTIST"] ?: folderArtist,
            path = path,
            modified = dir.lastModified,
        )
    }

    private companion object {
        const val MAX_DEPTH = 12
    }
}
