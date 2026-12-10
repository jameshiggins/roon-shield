package com.roonshield.wiki

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackCoverServiceTest {

    private fun groups(vararg g: String) = """{"release-groups":[${g.joinToString(",")}]}"""
    private fun group(id: String, score: Int, title: String, vararg artists: String) =
        """{"id":"$id","score":$score,"title":"$title","artist-credit":[${artists.joinToString(",") { """{"name":"$it"}""" }}]}"""

    private fun releases(vararg r: String) = """{"release-count":${r.size},"releases":[${r.joinToString(",")}]}"""
    private fun release(id: String, date: String?, back: Boolean) =
        """{"id":"$id",${date?.let { """"date":"$it",""" }.orEmpty()}"cover-art-archive":{"artwork":true,"front":true,"back":$back,"count":2}}"""

    @Test
    fun groupQuery_quotesTitleAndArtist_andSkipsVariousArtists() {
        assertEquals("releasegroup:\"Funeral\" AND artist:\"Arcade Fire\"", BackCoverService.groupQuery("Funeral", "Arcade Fire"))
        assertEquals("releasegroup:\"Say  Hello\"", BackCoverService.groupQuery("Say \"Hello\"", null))
        assertEquals("releasegroup:\"Pulp Fiction\"", BackCoverService.groupQuery("Pulp Fiction", "Various Artists"))
    }

    @Test
    fun pickGroup_takesTheSureMatchByTitleAndArtist() {
        val body = groups(
            group("live", 100, "Funeral (Live)", "Arcade Fire"),
            group("other", 100, "Funeral", "Lil Wayne"),
            group("right", 100, "Funeral", "Arcade Fire"),
        )
        assertEquals("right", BackCoverService.pickGroup(body, "Funeral", listOf("Arcade Fire")))
    }

    @Test
    fun pickGroup_foldsAccentsCaseAndPunctuation() {
        val body = groups(group("a", 95, "Ágætis byrjun", "Sigur Rós"))
        assertEquals("a", BackCoverService.pickGroup(body, "Agaetis Byrjun".replace("ae", "æ"), listOf("Sigur Ros")))
        val joint = groups(group("b", 90, "Watertown", "Frank Sinatra"))
        assertEquals("b", BackCoverService.pickGroup(joint, "watertown!", emptyList()))
    }

    @Test
    fun pickGroup_refusesWeakOrWrongMatches() {
        assertNull(BackCoverService.pickGroup(groups(group("a", 60, "Funeral", "Arcade Fire")), "Funeral", listOf("Arcade Fire")))
        assertNull(BackCoverService.pickGroup(groups(group("a", 100, "Funeral", "Lil Wayne")), "Funeral", listOf("Arcade Fire")))
        assertNull(BackCoverService.pickGroup(groups(group("a", 100, "Funeral Songs", "Arcade Fire")), "Funeral", listOf("Arcade Fire")))
        assertNull(BackCoverService.pickGroup("not json", "Funeral", emptyList()))
        assertNull(BackCoverService.pickGroup("{}", "Funeral", emptyList()))
    }

    @Test
    fun pickRelease_takesTheEarliestWithABack() {
        val body = releases(
            release("front-only", "2004-09-14", back = false),
            release("reissue", "2017-09-22", back = true),
            release("undated", null, back = true),
            release("original", "2005-02-28", back = true),
        )
        assertEquals("original", BackCoverService.pickRelease(body))
    }

    private fun results(vararg r: String) = """{"pagination":{"items":${r.size}},"results":[${r.joinToString(",")}]}"""
    private fun result(id: Int, title: String) = """{"id":$id,"type":"master","title":"$title","cover_image":"https://i.discogs.com/x.jpg"}"""
    private fun images(vararg i: String) = """{"id":1,"title":"Funeral","images":[${i.joinToString(",")}]}"""
    private fun image(type: String, uri: String, w: Int, h: Int) = """{"type":"$type","uri":"$uri","uri150":"$uri?150","width":$w,"height":$h}"""

    @Test
    fun pickDiscogsResults_takesTheAlbumByTitleAndArtist_inOrder() {
        val body = results(
            result(1, "Arcade Fire - Funeral (Live)"),
            result(2, "Lil Wayne - Funeral"),
            result(3, "Arcade Fire - Funeral"),
            result(4, "Arcade Fire (2) - Funeral"),
            result(5, "Arcade Fire* - Funeral"),
        )
        assertEquals(listOf("3", "4", "5"), BackCoverService.pickDiscogsResults(body, "Funeral", listOf("Arcade Fire")))
        // With no artist to go by, the title alone decides.
        assertEquals(listOf("2", "3", "4", "5"), BackCoverService.pickDiscogsResults(body, "Funeral", emptyList()))
        assertEquals(emptyList<String>(), BackCoverService.pickDiscogsResults("not json", "Funeral", emptyList()))
        assertEquals(emptyList<String>(), BackCoverService.pickDiscogsResults("{}", "Funeral", emptyList()))
    }

    @Test
    fun pickBackImage_takesTheFirstSquarePictureAfterTheFront() {
        val body = images(
            image("primary", "front", 600, 600),
            image("secondary", "booklet-spread", 1200, 600),
            image("secondary", "back", 600, 594),
            image("secondary", "label", 600, 600),
        )
        assertEquals("back", BackCoverService.pickBackImage(body))
    }

    @Test
    fun pickBackImage_nullWhenThereIsOnlyAFront_orNoPictures() {
        assertNull(BackCoverService.pickBackImage(images(image("primary", "front", 600, 600))))
        assertNull(BackCoverService.pickBackImage(images()))
        assertNull(BackCoverService.pickBackImage("""{"id":1}"""))
        assertNull(BackCoverService.pickBackImage(""))
    }

    @Test
    fun pickRelease_nullWhenNoReleaseHasABack() {
        assertNull(BackCoverService.pickRelease(releases(release("a", "2004", back = false))))
        assertNull(BackCoverService.pickRelease(releases()))
        assertNull(BackCoverService.pickRelease(""))
    }
}
