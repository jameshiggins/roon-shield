package com.roonshield.wiki

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumFactsServiceTest {

    private fun item(id: String, rank: String = "normal") =
        """{"mainsnak":{"datavalue":{"value":{"entity-type":"item","id":"$id"},"type":"wikibase-entityid"}},"rank":"$rank"}"""

    private fun claims(p175: List<String>) =
        AlbumFactsService.parseClaims("""{"entities":{"Q1":{"claims":{"P175":[${p175.joinToString(",")}]}}}}""", "Q1")!!

    @Test
    fun `performer ids put preferred first and skip deprecated`() {
        val c = claims(listOf(item("Q10"), item("Q20", rank = "preferred"), item("Q30", rank = "deprecated"), item("Q10")))
        assertEquals(listOf("Q20", "Q10"), AlbumFactsService.performerIds(c))
    }

    @Test
    fun `performers carry their name and wikipedia page`() {
        val body = """{"entities":{
            "Q10":{"labels":{"en":{"value":"Air"}},"sitelinks":{"enwiki":{"site":"enwiki","title":"Air (French band)"}}},
            "Q20":{"labels":{"en":{"value":"Somebody Obscure"}},"sitelinks":{}},
            "Q30":{"labels":{}}
        }}"""
        assertEquals(
            listOf(AlbumFactsService.Performer("Somebody Obscure", null), AlbumFactsService.Performer("Air", "Air (French band)")),
            AlbumFactsService.parsePerformers(body, listOf("Q30", "Q20", "Q10")),
        )
    }

    @Test
    fun `facts are read from the infobox`() {
        val box = AlbumInfobox.fields(
            """{{Infobox album
              | name = Rumours
              | released = {{start date|1977|2|4|df=yes}}
              | genre = * [[Pop rock]]
              * [[soft rock]]
              | length = 39:03
              | label = [[Warner Bros. Records|Warner Bros.]]
              | producer = * Fleetwood Mac
              * [[Ken Caillat]]
              * [[Richard Dashut]]
              }}""",
        )
        val facts = AlbumFactsService.factsFrom(box, "1977 studio album by Fleetwood Mac")
        assertEquals(
            AlbumFacts("4 February 1977", listOf("Warner Bros."), listOf("Pop rock", "Soft rock"), listOf("Fleetwood Mac", "Ken Caillat", "Richard Dashut"), "39:03"),
            facts,
        )
        assertEquals("Released 4 February 1977 · Warner Bros.", facts.line)
    }

    @Test
    fun `without an infobox date the description's year stands in`() {
        assertEquals("1971", AlbumFactsService.factsFrom(emptyMap(), "1971 studio album by J. J. Cale").released)
        assertNull(AlbumFactsService.factsFrom(emptyMap(), "Studio album by somebody").released)
        assertNull(AlbumFactsService.factsFrom(emptyMap(), null).released)
    }

    @Test
    fun `details line joins what is known`() {
        assertEquals("Released 1972 · Reprise / Warner", AlbumFacts("1972", listOf("Reprise", "Warner")).line)
        assertEquals("Released 1972", AlbumFacts("1972", emptyList()).line)
        assertEquals("Reprise", AlbumFacts(null, listOf("Reprise")).line)
        assertNull(AlbumFacts(null, emptyList()).line)
    }

    @Test
    fun `rows list what is known in reading order`() {
        assertEquals(
            listOf("Released" to "1972", "Genre" to "Folk rock, Country rock", "Length" to "37:10"),
            AlbumFacts("1972", emptyList(), genres = listOf("Folk rock", "Country rock"), length = "37:10").rows,
        )
        assertEquals(emptyList<Pair<String, String>>(), AlbumFacts(null, emptyList()).rows)
    }

    @Test
    fun `wikipedia pages carry their wikidata item`() {
        val body = """{"query":{"pages":{"1":{"title":"Harvest (Neil Young album)","extract":"Harvest is the fourth studio album by Canadian-American musician Neil Young.","pageprops":{"wikibase_item":"Q537983"}}}}}"""
        assertEquals("Q537983", WikipediaService.parseEntry(body)?.wikidataId)
    }
}
