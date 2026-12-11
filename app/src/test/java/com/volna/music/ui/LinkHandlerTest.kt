package com.volna.music.ui

import com.volna.music.data.innertube.YoutubeLink
import com.volna.music.ui.navigation.LinkHandler
import com.volna.music.ui.navigation.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkHandlerTest {
    @Test fun findsLinkInSharedText() {
        val l = LinkHandler.findLink("Послушай, классная песня: https://youtu.be/dQw4w9WgXcQ?si=abc (супер)")
        assertEquals("dQw4w9WgXcQ", (l as YoutubeLink.Video).videoId)
    }

    @Test fun musicWatchAndShortsAndMobile() {
        listOf(
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMdQw4w9WgXcQ",
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com/shorts/dQw4w9WgXcQ",
        ).forEach { assertTrue(it, LinkHandler.findLink(it) is YoutubeLink.Video) }
    }

    @Test fun plainWordsAreNotLinks() {
        assertNull(LinkHandler.findLink("Interesting information about music"))
    }

    @Test fun browseRoutes() {
        assertEquals(Route.Artist("UC123"), LinkHandler.routeForBrowse("UC123"))
        assertEquals(Route.Album("MPREb_x"), LinkHandler.routeForBrowse("MPREb_x"))
        assertEquals(Route.Playlist("PLx"), LinkHandler.routeForBrowse("VLPLx"))
    }
}
