package com.roonshield.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs the scanner against a real SMB server. Skipped unless SMB_TEST_URL is set, e.g.
 * `SMB_TEST_URL=smb://127.0.0.1:4450/Data/Storage/ SMB_TEST_DIR=/srv/data/Storage ./gradlew testDebugUnitTest`.
 * SMB_TEST_DIR is the same folder on local disk, where the test writes its FLAC files.
 */
class SmbStorageLiveTest {
    private val url: String? = System.getenv("SMB_TEST_URL")
    private val dir: String? = System.getenv("SMB_TEST_DIR")

    @Test fun `scans FLAC albums over SMB as a guest and with a sign-in`() {
        assumeTrue(url != null && dir != null)
        val root = File(dir!!, "InternalStorage/Music")
        FlacFiles.write(File(root, "John Coltrane/Blue Train/01.flac"), "Blue Train", "John Coltrane")
        FlacFiles.write(File(root, "Box/CD1/01.flac"), "Box Set", "A", albumArtist = "Various Artists")
        FlacFiles.write(File(root, "Box/CD2/01.flac"), "Box Set", "B", albumArtist = "Various Artists")
        File(root, "Lossy/Album").mkdirs()
        File(root, "Lossy/Album/01.mp3").writeBytes(ByteArray(8))

        val guest = FlacScanner().scan(SmbStorage.open(MusicLocation(url!!)))
        assertEquals(
            listOf("InternalStorage/Music/Box/CD1", "InternalStorage/Music/Box/CD2", "InternalStorage/Music/John Coltrane/Blue Train"),
            guest.map { it.path },
        )
        assertEquals(listOf("Box Set", "Box Set", "Blue Train"), guest.map { it.title })
        assertTrue(guest.all { it.modified > 0 })

        System.getenv("SMB_TEST_AUTH_URL")?.let { authUrl ->
            val signedIn = FlacScanner().scan(SmbStorage.open(MusicLocation(authUrl, "james", "secret")))
            assertEquals(guest.map { it.title }, signedIn.map { it.title })
            val refused = runCatching { SmbStorage.open(MusicLocation(authUrl, "james", "wrong")) }
            assertTrue(refused.isFailure)
        }
    }
}
