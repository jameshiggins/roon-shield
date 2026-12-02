package com.roonshield.ui.browse

import com.roonshield.roon.BrowsePage
import com.roonshield.roon.model.BrowseItem
import com.roonshield.roon.model.BrowseList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AboutSubjectTest {

    private fun row(title: String, subtitle: String? = null, image: String? = null, hint: String? = "list") =
        BrowseItem(title = title, subtitle = subtitle, imageKey = image, itemKey = "k_$title", hint = hint)

    private fun page(title: String, subtitle: String? = null) = BrowsePage(list = BrowseList(title = title, subtitle = subtitle, level = 1))

    @Test
    fun `an album page is about the album and its artist`() {
        val items = listOf(row("Play Album", hint = "action_list"), row("1. Rock and Sing", "Big Thief, Adrianne Lenker", hint = "action_list"))
        assertEquals(AboutSubject("Two Hands", "Big Thief", "Two Hands"), aboutSubject(page("Two Hands", "Big Thief"), items))
    }

    @Test
    fun `an artist page is about the artist, identified by one of their albums`() {
        val items = listOf(row("Play Artist", hint = "action_list"), row("Moon Safari", "Air", image = "img1"), row("Talkie Walkie", "Air", image = "img2"))
        assertEquals(AboutSubject(null, "Air", "Moon Safari"), aboutSubject(page("Air"), items))
    }

    @Test
    fun `other levels have no write-up`() {
        assertNull(aboutSubject(page("Road Trip"), listOf(row("Play Playlist", hint = "action_list"), row("Some Song", "Someone"))))
        assertNull(aboutSubject(null, emptyList()))
    }
}
