package com.roonshield.wiki

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumFactsServiceTest {

    private fun date(time: String, precision: Int, rank: String = "normal") =
        """{"mainsnak":{"datavalue":{"value":{"time":"$time","precision":$precision},"type":"time"}},"rank":"$rank"}"""

    private fun item(id: String, rank: String = "normal") =
        """{"mainsnak":{"datavalue":{"value":{"entity-type":"item","id":"$id"},"type":"wikibase-entityid"}},"rank":"$rank"}"""

    private fun claims(p577: List<String> = emptyList(), p264: List<String> = emptyList()) =
        AlbumFactsService.parseClaims(
            """{"entities":{"Q1":{"claims":{"P577":[${p577.joinToString(",")}],"P264":[${p264.joinToString(",")}]}}}}""",
            "Q1",
        )!!

    @Test
    fun `day precision date is written out in full`() {
        assertEquals("February 14, 1972", AlbumFactsService.releaseDate(claims(listOf(date("+1972-02-14T00:00:00Z", 11)))))
    }

    @Test
    fun `month and year precision drop what isn't known`() {
        assertEquals("March 1973", AlbumFactsService.releaseDate(claims(listOf(date("+1973-03-00T00:00:00Z", 10)))))
        assertEquals("1977", AlbumFactsService.releaseDate(claims(listOf(date("+1977-00-00T00:00:00Z", 9)))))
    }

    @Test
    fun `earliest date wins over reissues, deprecated ones ignored`() {
        val c = claims(
            listOf(
                date("+2011-09-26T00:00:00Z", 11),
                date("+1960-01-01T00:00:00Z", 11, rank = "deprecated"),
                date("+1973-03-01T00:00:00Z", 11),
            ),
        )
        assertEquals("March 1, 1973", AlbumFactsService.releaseDate(c))
    }

    @Test
    fun `no dates gives null`() {
        assertNull(AlbumFactsService.releaseDate(claims()))
    }

    @Test
    fun `label ids put preferred first`() {
        val c = claims(p264 = listOf(item("Q10"), item("Q20", rank = "preferred"), item("Q10")))
        assertEquals(listOf("Q20", "Q10"), AlbumFactsService.labelIds(c))
    }

    @Test
    fun `label names keep the requested order`() {
        val body = """{"entities":{"Q10":{"labels":{"en":{"value":"Reprise"}}},"Q20":{"labels":{}}}}"""
        assertEquals(listOf("Reprise"), AlbumFactsService.parseLabels(body, listOf("Q20", "Q10")))
    }

    @Test
    fun `details line joins what is known`() {
        assertEquals("Released 1972 · Reprise / Warner", AlbumFacts("1972", listOf("Reprise", "Warner")).line)
        assertEquals("Released 1972", AlbumFacts("1972", emptyList()).line)
        assertEquals("Reprise", AlbumFacts(null, listOf("Reprise")).line)
        assertNull(AlbumFacts(null, emptyList()).line)
    }

    @Test
    fun `wikipedia pages carry their wikidata item`() {
        val body = """{"query":{"pages":{"1":{"title":"Harvest (Neil Young album)","extract":"Harvest is the fourth studio album by Canadian-American musician Neil Young.","pageprops":{"wikibase_item":"Q537983"}}}}}"""
        assertEquals("Q537983", WikipediaService.parseEntry(body)?.wikidataId)
    }
}
