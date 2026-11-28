package com.roonshield.roon

import com.roonshield.roon.model.BrowseItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingNodesTest {

    @Test fun `streaming services are recognised, local nodes are not`() {
        assertTrue(StreamingNodes.isService("TIDAL"))
        assertTrue(StreamingNodes.isService(" qobuz "))
        assertFalse(StreamingNodes.isService("Library"))
        assertFalse(StreamingNodes.isService(null))
    }

    @Test fun `the user's own nodes inside a service are found`() {
        listOf("Your Favorites", "My TIDAL", "My Qobuz", "My Library", "Purchases", "Favourites")
            .forEach { assertTrue(it, StreamingNodes.isLibraryNode(it)) }
        listOf("What's New", "Genres", "Playlists", "TIDAL Rising")
            .forEach { assertFalse(it, StreamingNodes.isLibraryNode(it)) }
    }

    @Test fun `editorial album lists directly under a service are not the user's albums`() {
        assertTrue(StreamingNodes.isOwnAlbumsNode("Albums"))
        assertTrue(StreamingNodes.isOwnAlbumsNode("Favorite Albums"))
        assertFalse(StreamingNodes.isOwnAlbumsNode("New Albums"))
        assertFalse(StreamingNodes.isOwnAlbumsNode("Top Albums"))
    }

    @Test fun `any album list inside a library node counts`() {
        assertTrue(StreamingNodes.isAlbumsNode("Albums"))
        assertTrue(StreamingNodes.isAlbumsNode("Purchased Albums"))
        assertFalse(StreamingNodes.isAlbumsNode("Tracks"))
    }

    @Test fun `album keys ignore case and stray spacing`() {
        assertEquals(
            albumKey(BrowseItem(title = "Kind of Blue", subtitle = "Miles Davis")),
            albumKey(BrowseItem(title = " kind  of blue ", subtitle = "MILES DAVIS")),
        )
    }
}
