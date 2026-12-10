package com.roonshield.ui.browse

import com.roonshield.roon.model.BrowseItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.nio.file.Files

class LevelCacheTest {

    private fun album(title: String, artist: String, key: String, image: String = "img-$title") =
        BrowseItem(title = title, subtitle = artist, imageKey = image, itemKey = key)

    @Test
    fun ident_ignoresRoonsItemKey() {
        assertEquals(album("Funeral", "Arcade Fire", "12:3").ident(), album("Funeral", "Arcade Fire", "40:7").ident())
    }

    @Test
    fun stableKeys_areUnique_andSurviveARereadOfTheLevel() {
        val before = listOf(album("Funeral", "Arcade Fire", "1:0"), album("Funeral", "Arcade Fire", "1:1"), album("Two Hands", "Big Thief", "1:2"))
        val after = before.mapIndexed { i, it -> it.copy(itemKey = "9:$i") }
        val keys = stableKeys(before)
        assertEquals(3, keys.toSet().size)
        assertEquals(keys, stableKeys(after))
    }

    @Test
    fun level_isRememberedInMemoryAndOnDisk_underItsStamp() = runBlocking {
        val dir = Files.createTempDirectory("levels").toFile()
        LevelCache.dir = dir
        val items = listOf(album("Funeral", "Arcade Fire", "1:0"), album("Two Hands", "Big Thief", "1:1"))
        LevelCache.putLevel("test-level", "day1", items)
        assertSame(items, LevelCache.peek("test-level", "day1"))
        assertNull(LevelCache.peek("test-level", "day2"))
        assertNull(LevelCache.level("never-stored"))
        // Whole when stored with nothing said of a total; part of a level when the Core had more.
        assertEquals(true, LevelCache.peekComplete("test-level", "day1"))
        LevelCache.putLevel("test-part", "", items, total = 3001)
        assertEquals(false, LevelCache.peekComplete("test-part"))
        assertEquals(false, LevelCache.peekComplete("never-stored"))
        // Written where a later run will find it.
        assertEquals(2, dir.listFiles()!!.count { it.name.endsWith(".json") })

        LevelCache.putKeys("test-keys", setOf("a|b", "c|d"))
        assertEquals(setOf("a|b", "c|d"), LevelCache.keys("test-keys"))
        dir.deleteRecursively()
        LevelCache.dir = null
    }
}
