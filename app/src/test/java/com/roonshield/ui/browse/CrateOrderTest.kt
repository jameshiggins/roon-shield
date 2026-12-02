package com.roonshield.ui.browse

import com.roonshield.roon.model.BrowseItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrateOrderTest {

    private fun album(title: String, artist: String? = null) =
        BrowseItem(title = title, subtitle = artist, imageKey = null, itemKey = "k_$title", hint = null)

    @Test
    fun filingName_dropsLeadingTheAccentsAndPunctuation() {
        assertEquals("Band", filingName("The Band"))
        assertEquals("Olafur Arnalds", filingName("Ólafur Arnalds"))
        assertEquals("And You Will Know Us by the Trail of Dead", filingName("...And You Will Know Us by the Trail of Dead"))
        assertEquals("The", filingName("The The")) // only the leading article goes
        assertEquals("Theatre of Hate", filingName("Theatre of Hate")) // "The" must be a whole word
    }

    @Test
    fun dividerLetter_isFirstLetterOrHash() {
        assertEquals("B", dividerLetter("band"))
        assertEquals("#", dividerLetter("10cc"))
        assertEquals("#", dividerLetter(""))
    }

    @Test
    fun defaultOrder_filesByArtistThenTitle() {
        val items = listOf(
            album("Naturally", "J.J. Cale"),
            album("Stage Fright", "The Band"),
            album("Suddenly", "Billy Ocean"),
            album("Music From Big Pink", "The Band"),
        )
        val order = crateOrder(items, SortMode.Default, 0).map { it.title }
        assertEquals(listOf("Music From Big Pink", "Stage Fright", "Suddenly", "Naturally"), order)
    }

    @Test
    fun defaultOrder_fallsBackToTitleWhenThereIsNoArtist() {
        val items = listOf(album("Zebra", "ABBA"), album("Blue Train"), album("Kind of Blue", " "))
        assertEquals(listOf("Zebra", "Blue Train", "Kind of Blue"), crateOrder(items, SortMode.Default, 0).map { it.title })
    }

    @Test
    fun explicitSort_matchesTheGrid() {
        val items = listOf(album("Charlie", "x"), album("alpha", "z"), album("Bravo", "y"))
        assertEquals(applySort(items, SortMode.NameDesc, 0), crateOrder(items, SortMode.NameDesc, 0))
        assertEquals(applySort(items, SortMode.Shuffle, 7), crateOrder(items, SortMode.Shuffle, 7))
    }

    @Test
    fun sections_startAtTheFirstRecordOfEachLetter() {
        val filed = crateOrder(
            listOf(
                album("Naturally", "J.J. Cale"),
                album("Music From Big Pink", "The Band"),
                album("Suddenly", "Billy Ocean"),
                album("Troubadour", "J.J. Cale"),
                album("Deceptive Bends", "10cc"),
            ),
            SortMode.Default, 0,
        )
        assertEquals(
            listOf(CrateSection("#", 0), CrateSection("B", 1), CrateSection("J", 3)),
            crateSections(filed, SortMode.Default),
        )
    }

    @Test
    fun sections_followTheSortedField() {
        val byTitle = crateOrder(listOf(album("Aja", "Steely Dan"), album("Blue", "Joni Mitchell")), SortMode.NameAsc, 0)
        assertEquals(listOf("A", "B"), crateSections(byTitle, SortMode.NameAsc).map { it.letter })
    }

    @Test
    fun sections_areEmptyWhenTheOrderIsNotAlphabetical() {
        val items = listOf(album("Aja", "Steely Dan"), album("Blue", "Joni Mitchell"))
        assertTrue(crateSections(items, SortMode.Shuffle).isEmpty())
        assertTrue(crateSections(items, SortMode.Reverse).isEmpty())
    }
}
