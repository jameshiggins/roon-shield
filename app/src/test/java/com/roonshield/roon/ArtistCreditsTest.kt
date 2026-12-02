package com.roonshield.roon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistCreditsTest {

    @Test
    fun `names split on Roon's separators`() {
        assertEquals(listOf("Big Thief", "Adrianne Lenker"), ArtistCredits.names("Big Thief / Adrianne Lenker")) // now playing
        assertEquals(listOf("Big Thief", "Adrianne Lenker"), ArtistCredits.names("Big Thief, Adrianne Lenker")) // track rows
        assertEquals(emptyList<String>(), ArtistCredits.names(null))
    }

    @Test
    fun `link markup in search results is reduced to the names`() {
        assertEquals("Lucas Jussen / Arthur Jussen", ArtistCredits.plain("[[34242170|Lucas Jussen]] / [[34242426|Arthur Jussen]]"))
        assertEquals("Omnia feat. Jonny Rose", ArtistCredits.plain("[[12197726|Omnia]] feat. [[10198650|Jonny Rose]]"))
        assertEquals("Big Thief", ArtistCredits.plain("Big Thief")) // library rows are already plain
        assertNull(ArtistCredits.plain(null))
    }

    @Test
    fun `same act ignores case, accents, a leading The and an ensemble suffix`() {
        assertTrue(ArtistCredits.sameAct("the band", "The Band"))
        assertTrue(ArtistCredits.sameAct("João Gilberto", "Joao Gilberto"))
        assertTrue(ArtistCredits.sameAct("Miles Davis", "Miles Davis Quintet"))
        assertFalse(ArtistCredits.sameAct("Yes", "Yes Please")) // too short to be a containment match
        assertFalse(ArtistCredits.sameAct("John Cale", "J.J. Cale"))
    }

    @Test
    fun `the album artist replaces a track's list of contributors`() {
        assertEquals("Big Thief", ArtistCredits.display("Big Thief / Adrianne Lenker", "Big Thief"))
        assertEquals("Miles Davis", ArtistCredits.display("Miles Davis / John Coltrane / Bill Evans / Paul Chambers / Jimmy Cobb", "Miles Davis"))
        assertEquals("Miles Davis Quintet", ArtistCredits.display("Miles Davis / John Coltrane", "Miles Davis Quintet"))
        // A joint billing is the album's artist as a whole.
        assertEquals("Stan Getz / João Gilberto", ArtistCredits.display("Stan Getz / João Gilberto / Astrud Gilberto / Antônio Carlos Jobim", "Stan Getz / João Gilberto"))
    }

    @Test
    fun `a track by someone else keeps its own credits`() {
        assertEquals("Dick Dale", ArtistCredits.display("Dick Dale", "Various Artists")) // compilation
        assertEquals("Dick Dale", ArtistCredits.display("Dick Dale", null)) // album not found
        assertEquals("Big Thief", ArtistCredits.display(null, "Big Thief"))
        assertNull(ArtistCredits.display(" ", null))
    }

    @Test
    fun `the album is picked by the track's credits`() {
        val sameTitle = listOf("Sharon Jones & the Dap-Kings", "J.J. Cale")
        assertEquals("J.J. Cale", ArtistCredits.pickAlbumArtist("J.J. Cale", sameTitle))
        assertNull(ArtistCredits.pickAlbumArtist("Somebody Else", sameTitle)) // two candidates, neither credited
        assertEquals("Various Artists", ArtistCredits.pickAlbumArtist("Dick Dale", listOf("Various Artists"))) // the only one
        assertNull(ArtistCredits.pickAlbumArtist("Dick Dale", emptyList()))
    }

    @Test
    fun `album track rows only name someone other than the album's artist`() {
        assertNull(ArtistCredits.trackCredit("Big Thief, Adrianne Lenker", "Big Thief"))
        assertNull(ArtistCredits.trackCredit("Fleetwood Mac", "Fleetwood Mac"))
        assertEquals("Dick Dale", ArtistCredits.trackCredit("Dick Dale", "Various Artists"))
        assertEquals("3:45", ArtistCredits.trackCredit("3:45", "Big Thief")) // not a credit line at all: left alone
        assertEquals("Big Thief", ArtistCredits.trackCredit("Big Thief", null))
    }
}
