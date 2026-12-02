package com.roonshield.wiki

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Infobox snippets below are taken from the live articles named in each test. */
class AlbumInfoboxTest {

    @Test
    fun `fields are the box's own, not a nested template's`() {
        val box = AlbumInfobox.fields(
            """Lead text.
            {{Infobox album <!-- See Wikipedia:WikiProject_Albums -->
            | name       = Portrait in Jazz
            | type       = studio
            | artist     = [[Bill Evans|The Bill Evans Trio]]
            | alt        =
            | released   = 1960
            | misc       = {{Singles
             | name        = Something else
             | type        = single
            }}
            }}
            ''Portrait in Jazz'' is an album.""",
        )
        assertEquals("Portrait in Jazz", box["name"])
        assertEquals("studio", box["type"])
        assertEquals("[[Bill Evans|The Bill Evans Trio]]", box["artist"]) // the link's own pipe is not a field break
        assertEquals("1960", box["released"])
        assertNull(box["alt"]) // empty fields are absent
    }

    @Test
    fun `a page without an album infobox has no fields`() {
        assertEquals(emptyMap<String, String>(), AlbumInfobox.fields("{{Infobox musical artist | name = J. J. Cale }}"))
    }

    @Test
    fun `dates - templates, plain text, footnotes and comments`() {
        assertEquals("4 February 1977", AlbumInfobox.date("{{start date|1977|2|4|df=yes}}")) // Rumours
        assertEquals("August 17, 1959", AlbumInfobox.date("{{start date|1959|08|17}}")) // Kind of Blue
        assertEquals("March 1964", AlbumInfobox.date("{{Start date|1964|3}}")) // Getz/Gilberto
        assertEquals("1960", AlbumInfobox.date("1960")) // Portrait in Jazz
        // Naturally: the footnote goes with the reference list, not the date
        val naturally = AlbumInfobox.fields(
            "{{Infobox album\n| released = October 25, 1971<ref>{{cite web|url=http://www.jjcale.com/music.html|title=Music|accessdate=2011-03-09}}</ref>\n| length = 31:41\n}}",
        )
        assertEquals("October 25, 1971", AlbumInfobox.date(naturally["released"]))
        // Sgt. Pepper: an editors' comment precedes the template
        val pepper = AlbumInfobox.fields("{{Infobox album\n| released = <!-- earliest known date only -->{{Start date|1967|5|26|df=yes}}\n}}")
        assertEquals("26 May 1967", AlbumInfobox.date(pepper["released"]))
        assertNull(AlbumInfobox.date("TBA"))
        assertNull(AlbumInfobox.date(null))
    }

    @Test
    fun `labels are the linked names, without country prefixes or catalogue numbers`() {
        assertEquals(listOf("A&M", "Shelter"), AlbumInfobox.names("UK: [[A&M Records|A&M]] <br />USA: [[Shelter Records|Shelter]]")) // Naturally
        assertEquals(listOf("ECM"), AlbumInfobox.names("[[ECM Records|ECM]] 1064/65 ST")) // The Köln Concert
        assertEquals(listOf("Riverside"), AlbumInfobox.names("[[Riverside Records|Riverside]]<br><small>RLP 12-315</small>")) // Portrait in Jazz
        assertEquals(listOf("Parlophone", "Capitol"), AlbumInfobox.names("*[[Parlophone]]\n*[[Capitol Records|Capitol]]")) // Sgt. Pepper
        assertEquals(listOf("Self-released"), AlbumInfobox.names("Self-released")) // nothing linked: the text itself
    }

    @Test
    fun `genres - bullets, comma lists and list templates`() {
        assertEquals(listOf("Jazz", "bossa nova"), AlbumInfobox.names("[[Jazz]], [[bossa nova]]")) // Getz/Gilberto
        assertEquals(
            listOf("Rock and roll", "surf rock", "pop", "soul", "country"),
            AlbumInfobox.names("{{hlist|[[Rock and roll]]|[[surf rock]]|[[Pop music|pop]]|[[Soul music|soul]]|[[Country music|country]]}}"), // Pulp Fiction
        )
        assertEquals(
            listOf("Rock", "pop", "psychedelia", "art rock"),
            AlbumInfobox.names("* [[Rock music|Rock]]\n* [[pop music|pop]]\n* [[psychedelic music|psychedelia]]\n* {{nowrap|[[art rock]]}}"), // Sgt. Pepper
        )
    }

    @Test
    fun `plain items - bullets, breaks and list templates`() {
        assertEquals(listOf("Fleetwood Mac", "Ken Caillat", "Richard Dashut"), AlbumInfobox.items("* Fleetwood Mac\n* [[Ken Caillat]]\n* [[Richard Dashut]]")) // Rumours
        assertEquals(listOf("Quentin Tarantino", "Lawrence Bender"), AlbumInfobox.items("[[Quentin Tarantino]]<br />[[Lawrence Bender]]")) // Pulp Fiction
        assertEquals(listOf("French", "English", "German"), AlbumInfobox.items("{{flatlist|\n* French\n* English\n* German\n}}")) // Tour de France Soundtracks
        assertEquals(listOf("The Köln Concert"), AlbumInfobox.items("The {{lang|de|Köln}} Concert"))
        assertEquals(listOf("6 December 1966 – 21 April 1967"), AlbumInfobox.items("6 December 1966&nbsp;– 21 April 1967"))
        assertEquals(emptyList<String>(), AlbumInfobox.items(null))
    }

    @Test
    fun `running times`() {
        assertEquals("39:03", AlbumInfobox.length("39:03"))
        assertEquals("37:26", AlbumInfobox.length("{{duration|m=37|s=26}}")) // Avalon
        assertEquals("1:06:07", AlbumInfobox.length("{{Duration|h=1|m=6|s=7}}")) // The Köln Concert
        assertEquals("43:20", AlbumInfobox.length("43:20 (original LP)<br>61:13 (CD reissue)")) // Portrait in Jazz
        assertNull(AlbumInfobox.length("about forty minutes"))
    }

    @Test
    fun `wikitext comes out of the revisions response`() {
        val body = """{"query":{"pages":[{"pageid":1,"title":"X","revisions":[{"slots":{"main":{"contentmodel":"wikitext","content":"{{Infobox album\n| name = X\n}}"}}}]}]}}"""
        assertEquals("X", AlbumInfobox.fields(WikipediaService.parseWikitext(body))["name"])
        assertEquals("", WikipediaService.parseWikitext("""{"query":{"pages":[{"title":"X","missing":true}]}}"""))
    }
}
