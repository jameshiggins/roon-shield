package com.roonshield.local

import com.roonshield.roon.model.BrowseItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalLibraryTest {

    @get:Rule val tmp = TemporaryFolder()

    // ---- FLAC tags ----

    @Test fun `reads album and artist tags`() {
        val tags = FlacTags.read(FlacFiles.bytes(mapOf("album" to "Blue Train", "ARTIST" to "John Coltrane")).inputStream())!!
        assertEquals("Blue Train", tags["ALBUM"])
        assertEquals("John Coltrane", tags["ARTIST"])
    }

    @Test fun `skips embedded cover art and a leading ID3 tag`() {
        val tags = FlacTags.read(FlacFiles.bytes(mapOf("ALBUM" to "Öçé – Live"), pictureBytes = 300_000, id3Bytes = 2_000).inputStream())!!
        assertEquals("Öçé – Live", tags["ALBUM"])
    }

    @Test fun `a file that is not FLAC, or is cut short, gives null`() {
        assertNull(FlacTags.read("RIFF....WAVEfmt ".toByteArray().inputStream()))
        assertNull(FlacTags.read(FlacFiles.bytes(mapOf("ALBUM" to "X")).copyOf(50).inputStream()))
        assertNull(FlacTags.read(ByteArray(0).inputStream()))
    }

    // ---- Scanner ----

    private fun library(): File {
        val root = tmp.newFolder("music")
        FlacFiles.write(File(root, "John Coltrane/Blue Train/01 Blue Train.flac"), "Blue Train", "John Coltrane")
        FlacFiles.write(File(root, "John Coltrane/Blue Train/02 Moment's Notice.flac"), "Blue Train", "John Coltrane")
        // multi-disc, with an album artist that differs from the track artist
        FlacFiles.write(File(root, "Various/Blue Note Box/CD1/01.flac"), "Blue Note Box", "Lee Morgan", albumArtist = "Various Artists")
        FlacFiles.write(File(root, "Various/Blue Note Box/CD2/01.flac"), "Blue Note Box", "Art Blakey", albumArtist = "Various Artists")
        // untagged: falls back to folder names
        FlacFiles.write(File(root, "Nina Simone/Pastel Blues/01.flac"), null, null)
        // not FLAC: must be ignored
        File(root, "Podcasts/Episode").mkdirs()
        File(root, "Podcasts/Episode/ep1.mp3").writeBytes(ByteArray(16))
        File(root, "John Coltrane/Blue Train/cover.jpg").writeBytes(ByteArray(16))
        File(root, ".hidden/Secret").mkdirs()
        FlacFiles.write(File(root, ".hidden/Secret/01.flac"), "Secret", "Nobody")
        return root
    }

    @Test fun `finds one entry per folder that holds FLAC files and nothing else`() {
        val found = FlacScanner().scan(FileNode(library()))
        assertEquals(
            listOf("John Coltrane/Blue Train", "Nina Simone/Pastel Blues", "Various/Blue Note Box/CD1", "Various/Blue Note Box/CD2"),
            found.map { it.path },
        )
        val index = LocalAlbumIndex("smb://x/", 1L, found)
        assertEquals(3, index.albumCount) // the two discs are one album
        assertEquals(LocalAlbum("Pastel Blues", "Nina Simone", "Nina Simone/Pastel Blues"), found[1].copy(modified = 0))
        assertEquals("Various Artists", found[2].artist)
    }

    @Test fun `a rescan reuses unchanged folders without opening their files`() {
        val root = library()
        val first = FlacScanner().scan(FileNode(root))
        val opened = ArrayList<String>()
        val second = FlacScanner(known = first.associateBy { it.path }).scan(FileNode(root, opened))
        assertEquals(first, second)
        assertTrue("opened $opened", opened.isEmpty())
    }

    // ---- Matching against Roon ----

    private val matcher = LocalAlbumMatcher(
        LocalAlbumIndex(
            "smb://x/", 1L,
            listOf(
                LocalAlbum("Kind Of Blue (Legacy Edition) [Disc 2]", "Miles Davis"),
                LocalAlbum("The Köln Concert", "Keith Jarrett"),
                LocalAlbum("Blue Note Box", "Various Artists"),
                LocalAlbum("Ella & Louis", "Ella Fitzgerald"),
                LocalAlbum("Greatest Hits", "Queen"),
            ),
        ),
    )

    @Test fun `a Roon album matches its files despite edition, case, accents and articles`() {
        assertTrue(matcher.matches(BrowseItem(title = "Kind of Blue", subtitle = "Miles Davis")))
        assertTrue(matcher.matches(BrowseItem(title = "Köln Concert", subtitle = "Keith Jarrett")))
        assertTrue(matcher.matches(BrowseItem(title = "The Koln Concert", subtitle = "Keith Jarrett")))
        assertTrue(matcher.matches(BrowseItem(title = "Ella and Louis", subtitle = "Ella Fitzgerald / Louis Armstrong")))
        assertTrue(matcher.matches(BrowseItem(title = "Blue Note Box", subtitle = "Lee Morgan")))
    }

    @Test fun `an album that is not on the storage never matches`() {
        assertFalse(matcher.matches(BrowseItem(title = "A Love Supreme", subtitle = "John Coltrane")))
        // same title, different artist: a streaming "Greatest Hits" is not the local one
        assertFalse(matcher.matches(BrowseItem(title = "Greatest Hits", subtitle = "ABBA")))
        assertFalse(matcher.matches(BrowseItem(title = null, subtitle = null)))
    }

    // ---- Location ----

    @Test fun `storage addresses are tidied into smb urls`() {
        assertEquals("smb://nas/music/", MusicLocation("\\\\nas\\music").normalizedUrl)
        assertEquals("smb://nas/music/flac/", MusicLocation("nas/music/flac").normalizedUrl)
        assertEquals("smb://192.168.50.118/Data/Storage/", MusicLocation.rockDefault("192.168.50.118").normalizedUrl)
    }
}
