package com.roonshield.wiki

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WikipediaServiceTest {

    private fun page(id: String, title: String, extract: String, disambig: Boolean = false): String {
        val props = if (disambig) ""","pageprops":{"disambiguation":""}""" else ""
        return """"$id":{"pageid":$id,"ns":0,"title":"$title","extract":"$extract"$props}"""
    }

    private fun body(vararg pages: String) =
        """{"batchcomplete":"","query":{"pages":{${pages.joinToString(",")}}}}"""

    @Test
    fun `parses title and extract`() {
        val entry = WikipediaService.parseEntry(
            body(page("42", "Aja (album)", "Aja is the sixth studio album by the American rock band Steely Dan, released in 1977.")),
        )
        assertEquals("Aja (album)", entry?.title)
        assertEquals(true, entry?.extract?.startsWith("Aja is the sixth"))
    }

    @Test
    fun `missing page returns null`() {
        val missing = """"-1":{"ns":0,"title":"No Such Album (album)","missing":""}"""
        assertNull(WikipediaService.parseEntry(body(missing)))
    }

    @Test
    fun `disambiguation and stub pages are skipped`() {
        val entry = WikipediaService.parseEntry(
            body(
                page("7", "Genesis", "Genesis may refer to: several things best listed elsewhere in this page.", disambig = true),
                page("9", "Genesis (band)", "Genesis are an English rock band formed at Charterhouse School, Godalming, Surrey, in 1967."),
            ),
        )
        assertEquals("Genesis (band)", entry?.title)
    }

    @Test
    fun `short extracts are rejected`() {
        assertNull(WikipediaService.parseEntry(body(page("3", "X", "Too short."))))
    }

    @Test
    fun `garbage json returns null`() {
        assertNull(WikipediaService.parseEntry("not json at all"))
    }

    @Test
    fun `release noise is stripped from album titles`() {
        assertEquals("Tour De France", WikipediaService.cleanTitle("Tour De France (2009 Digital Remaster; 2009 Remaster)"))
        assertEquals("Rumours", WikipediaService.cleanTitle("Rumours [Deluxe Edition]"))
        assertEquals("Aja", WikipediaService.cleanTitle("Aja (1977)"))
    }

    // ---- What a page is about ----

    private val naturally = WikiEntry(
        "Naturally (J. J. Cale album)",
        "Naturally is the debut studio album by American musician J. J. Cale. It was released in 1971.",
        description = "1971 studio album by J. J. Cale",
    )
    private val cale = WikiEntry(
        "J. J. Cale",
        "John Weldon \"J. J.\" Cale was an American guitarist, singer, and songwriter. His albums include Naturally.",
        description = "American singer-songwriter (1938–2013)",
    )
    private val afterMidnight = WikiEntry(
        "After Midnight (J. J. Cale song)",
        "\"After Midnight\" is a rock song by J. J. Cale, first released in 1966, later on the album Naturally.",
        description = "1966 single by J. J. Cale",
    )

    @Test
    fun `kind comes from the short description`() {
        assertEquals(WikiKind.Album, WikipediaService.kindOf(naturally))
        assertEquals(WikiKind.Artist, WikipediaService.kindOf(cale))
        assertEquals(WikiKind.Song, WikipediaService.kindOf(afterMidnight)) // "single … album" is a song
    }

    @Test
    fun `without a description the opening sentence decides, earliest word first`() {
        val album = WikiEntry("Santana (1969 album)", "Santana is the debut studio album by Latin rock band Santana. It was released in 1969.")
        val band = WikiEntry("Santana (band)", "Santana is an American rock band formed in San Francisco in 1966. Their debut album followed in 1969.")
        assertEquals(WikiKind.Album, WikipediaService.kindOf(album))
        assertEquals(WikiKind.Artist, WikipediaService.kindOf(band))
    }

    @Test
    fun `a title that ends in Band is not a band`() {
        val pepper = WikiEntry(
            "Sgt. Pepper's Lonely Hearts Club Band",
            "Sgt. Pepper's Lonely Hearts Club Band is the eighth studio album by the English rock band the Beatles. It was released in 1967.",
        )
        assertEquals(WikiKind.Album, WikipediaService.kindOf(pepper))
    }

    @Test
    fun `non-music pages, films and discographies are none of the above`() {
        val race = WikiEntry(
            "Tour de France",
            "The Tour de France is an annual road cycling race held primarily in France, except during the World Wars; L'Équipe descends from its founding newspaper.",
            description = "Annual multiple-stage bicycle race",
        )
        val film = WikiEntry("Purple Rain (film)", "Purple Rain is a 1984 American romantic rock musical drama film starring Prince.", description = "1984 film by Albert Magnoli")
        val list = WikiEntry("Miles Davis discography", "The discography of American jazz trumpeter Miles Davis consists of at least 60 studio albums.")
        assertEquals(WikiKind.Other, WikipediaService.kindOf(race)) // "except" must not read as "EP"
        assertEquals(WikiKind.Other, WikipediaService.kindOf(film))
        assertEquals(WikiKind.Other, WikipediaService.kindOf(list))
    }

    @Test
    fun `an album lookup never accepts the artist, a song, or another act's record`() {
        val artists = listOf("J.J. Cale")
        assertTrue(WikipediaService.isAlbumPage(naturally, "Naturally", artists, matchTitle = true))
        assertFalse(WikipediaService.isAlbumPage(cale, "Naturally", artists, matchTitle = false))
        assertFalse(WikipediaService.isAlbumPage(afterMidnight, "Naturally", artists, matchTitle = false))
        val other = WikiEntry("Naturally (Sharon Jones album)", "Naturally is the second studio album by Sharon Jones & the Dap-Kings.", description = "2005 studio album by Sharon Jones & the Dap-Kings")
        assertFalse(WikipediaService.isAlbumPage(other, "Naturally", artists, matchTitle = true))
    }

    @Test
    fun `a search hit must carry the album's own title`() {
        val okie = WikiEntry("Okie (album)", "Okie is the third studio album by J. J. Cale.", description = "1974 studio album by J. J. Cale")
        assertFalse(WikipediaService.isAlbumPage(okie, "Naturally", listOf("J.J. Cale"), matchTitle = true))
        assertTrue(WikipediaService.isAlbumPage(okie, "Okie (Remastered)", listOf("J.J. Cale"), matchTitle = true))
    }

    @Test
    fun `album credit accepts joint billings and ensemble names`() {
        val basement = WikiEntry("The Basement Tapes", "The Basement Tapes is the sixteenth album by Bob Dylan and his second with the Band.", description = "1975 studio album by Bob Dylan and the Band")
        assertTrue(WikipediaService.isAlbumPage(basement, "The Basement Tapes", listOf("Bob Dylan & The Band"), matchTitle = true))
        val portrait = WikiEntry("Portrait in Jazz", "Portrait in Jazz is the fifth studio album by jazz pianist Bill Evans.", description = "1960 studio album by Bill Evans")
        assertTrue(WikipediaService.isAlbumPage(portrait, "Portrait in Jazz", listOf("Bill Evans Trio"), matchTitle = true))
    }

    @Test
    fun `an artist search hit must be an artist with that name`() {
        assertTrue(WikipediaService.isArtistPage(cale, "J.J. Cale")) // spacing and dots don't matter
        assertFalse(WikipediaService.isArtistPage(naturally, "J.J. Cale")) // their album is not them
        val other = WikiEntry("John Cale", "John Davies Cale is a Welsh musician, composer and record producer.", description = "Welsh musician (born 1942)")
        assertFalse(WikipediaService.isArtistPage(other, "J.J. Cale"))
    }

    @Test
    fun `artist lines split on Roon's separators`() {
        assertEquals(listOf("Stan Getz", "João Gilberto"), WikipediaService.artistNames("Stan Getz / João Gilberto"))
        assertEquals(listOf("Crosby, Stills, Nash & Young"), WikipediaService.artistNames("Crosby, Stills, Nash & Young"))
        assertEquals(emptyList<String>(), WikipediaService.artistNames(null))
    }

    @Test
    fun `asked titles resolve through redirects in the order asked`() {
        val body = """{"query":{
            "normalized":[{"from":"abbey road (album)","to":"Abbey road (album)"}],
            "redirects":[{"from":"Abbey road (album)","to":"Abbey Road"}],
            "pages":{
              ${page("2", "Abbey Road, London", "Abbey Road is a thoroughfare in the borough of Camden and the City of Westminster in London.")},
              ${page("1", "Abbey Road", "Abbey Road is the eleventh studio album by the English rock band the Beatles, released in 1969.")},
              "-1":{"ns":0,"title":"Abbey Road (Beatles album)","missing":""}
            }}}"""
        val resolved = WikipediaService.resolveTitles(body, listOf("Abbey Road (Beatles album)", "abbey road (album)", "Abbey Road, London"))
        assertEquals(listOf("Abbey Road", "Abbey Road, London"), resolved.map { it.title })
    }

    @Test
    fun `real subtitles are kept`() {
        assertEquals(
            "Everything Harmony (Album of the Year)",
            WikipediaService.cleanTitle("Everything Harmony (Album of the Year)"),
        )
    }
}
