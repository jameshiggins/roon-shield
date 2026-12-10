package com.roonshield.roon

import com.roonshield.roon.model.BrowseItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAlbumsTest {

    private fun entry(artist: String, vararg titles: String) =
        """{"artists":["$artist"],"titles":[${titles.joinToString(",") { "\"$it\"" }}]}"""

    private fun index(vararg entries: String) =
        LocalAlbums.parse("""{"version":1,"root":"F:\\Music","albums":[${entries.joinToString(",")}]}""")!!

    private fun album(title: String, artist: String) = BrowseItem(title = title, subtitle = artist)

    private val shelf = index(
        entry("Arcade Fire", "Funeral (2004)", "Funeral"),
        entry("Belle and Sebastian", "Belle and Sebastian Write About Love (2010)"),
        entry("Sigur Rós", "Ágætis byrjun (1999)"),
        entry("Beck", "Ride Lonesome (2024)"),
        entry("The Future Sound of London", "From the Archives, Volume 7 (2012)"),
        entry("Gorillaz", "(Dare) (EP Series) (2006)"),
        entry("The Rolling Stones", "12 × 5 (1964)", "12×5"),
        entry("Simon & Garfunkel", "Bookends (1968)"),
    )

    @Test
    fun albumOnFile_isLocal_whateverTheSpelling() {
        assertTrue(shelf.isLocal(album("Funeral", "Arcade Fire")))
        assertTrue(shelf.isLocal(album("Funeral (Deluxe Edition)", "ARCADE FIRE")))
        assertTrue(shelf.isLocal(album("Agaetis Byrjun".replace("ae", "æ").replace("Agæ", "Ágæ"), "Sigur Ros")))
        assertTrue(shelf.isLocal(album("From the Archives, Vol. 7", "Future Sound of London")))
        assertTrue(shelf.isLocal(album("(Dare) (EP Series)", "Gorillaz")))
        assertTrue(shelf.isLocal(album("12 X 5", "The Rolling Stones")))
        assertTrue(shelf.isLocal(album("Bookends", "Simon and Garfunkel")))
    }

    @Test
    fun titleCarryingTheArtistInOnePlaceOnly_stillMatches() {
        assertTrue(shelf.isLocal(album("Write About Love", "Belle and Sebastian")))
    }

    @Test
    fun creditsAreReadOneNameAtATime_andThroughLinkMarkup() {
        assertTrue(shelf.isLocal(album("Ride Lonesome", "Beck with Sierra Ferrell")))
        assertTrue(shelf.isLocal(album("Ride Lonesome", "Sierra Ferrell / Beck")))
        assertTrue(shelf.isLocal(album("Funeral", "[[43642|Arcade Fire]]")))
    }

    @Test
    fun albumNotOnFile_isNotLocal() {
        // Same artist, another record.
        assertFalse(shelf.isLocal(album("Reflektor", "Arcade Fire")))
        // Same title, somebody else's.
        assertFalse(shelf.isLocal(album("Funeral", "Lil Wayne")))
        // A short title inside a longer one is not a match on its own.
        assertFalse(shelf.isLocal(album("Fun", "Arcade Fire")))
        assertFalse(shelf.isLocal(BrowseItem(title = null, subtitle = "Arcade Fire")))
    }

    @Test
    fun backCover_isWhatThePcFound_checkedNone_orNotLookedYet() {
        val covers = LocalAlbums.parse(
            """{"albums":[
                {"artists":["Arcade Fire"],"titles":["Funeral (2004)","Funeral"],"back":"ab12.jpg"},
                {"artists":["Big Thief"],"titles":["Two Hands (2019)"],"back":""},
                {"artists":["Biosphere"],"titles":["N-Plants (2011)"]}
            ]}""",
        )!!
        assertEquals("ab12.jpg", covers.backFor(album("Funeral", "Arcade Fire")))
        assertEquals("", covers.backFor(album("Two Hands", "Big Thief")))
        assertNull(covers.backFor(album("N-Plants", "Biosphere")))
        assertNull(covers.backFor(album("Reflektor", "Arcade Fire")))
        assertTrue(covers.isLocal(album("N-Plants", "Biosphere")))
    }

    @Test
    fun listThatCannotBeRead_orNamesNothing_isNoList() {
        assertNull(LocalAlbums.parse("not json"))
        assertNull(LocalAlbums.parse("""{"albums":[]}"""))
        assertNull(LocalAlbums.parse(""))
        // A byte-order mark in front (PowerShell's habit) is read past.
        assertNotNull(LocalAlbums.parse("\uFEFF" + """{"albums":[${entry("Air", "Moon Safari")}]}"""))
        assertEquals(8, shelf.size)
    }
}
