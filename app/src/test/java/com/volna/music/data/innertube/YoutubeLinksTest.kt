package com.volna.music.data.innertube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YoutubeLinksTest {
    private val id = "dQw4w9WgXcQ"

    @Test fun watch_urls_of_all_hosts() {
        for (u in listOf(
            "https://www.youtube.com/watch?v=$id",
            "http://youtube.com/watch?v=$id&feature=share",
            "https://m.youtube.com/watch?v=$id",
            "https://music.youtube.com/watch?v=$id&si=abc",
            "youtube.com/watch?v=$id",
            "www.youtube.com/watch?feature=x&v=$id",
            "https://youtu.be/$id",
            "https://youtu.be/$id?si=xyz",
            "youtu.be/$id",
            "https://www.youtube.com/shorts/$id",
            "https://www.youtube.com/live/$id?feature=share",
            "https://www.youtube.com/embed/$id",
            "https://www.youtube-nocookie.com/embed/$id",
            "https://www.youtube.com/v/$id",
            "  https://youtu.be/$id  ",
            id,
        )) {
            assertEquals(u, id, YoutubeLinks.videoId(u))
        }
    }

    @Test fun video_with_playlist_and_time() {
        val l = YoutubeLinks.parse("https://www.youtube.com/watch?v=$id&list=PLabcdefghijklmnop&t=1m30s") as YoutubeLink.Video
        assertEquals(id, l.videoId)
        assertEquals("PLabcdefghijklmnop", l.playlistId)
        assertEquals(90, l.startSeconds)
        assertEquals(42, (YoutubeLinks.parse("https://youtu.be/$id?t=42") as YoutubeLink.Video).startSeconds)
        assertEquals(3723, (YoutubeLinks.parse("https://youtu.be/$id?t=1h2m3s") as YoutubeLink.Video).startSeconds)
    }

    @Test fun playlist_links() {
        assertEquals(YoutubeLink.Playlist("PLabcdefghijklmnop"), YoutubeLinks.parse("https://www.youtube.com/playlist?list=PLabcdefghijklmnop"))
        assertEquals(YoutubeLink.Playlist("OLAK5uy_kNWGJvgWVqlt5LsFDL9Sdluly4M8TvGkM"), YoutubeLinks.parse("https://music.youtube.com/playlist?list=OLAK5uy_kNWGJvgWVqlt5LsFDL9Sdluly4M8TvGkM"))
        // watch без v, но со списком
        assertEquals(YoutubeLink.Playlist("PLabcdefghijklmnop"), YoutubeLinks.parse("https://www.youtube.com/watch?list=PLabcdefghijklmnop"))
    }

    @Test fun channel_and_browse_links() {
        assertEquals(YoutubeLink.Browse("UCRr1xG_2WIDs18a6cIiCxeA"), YoutubeLinks.parse("https://music.youtube.com/channel/UCRr1xG_2WIDs18a6cIiCxeA"))
        assertEquals(YoutubeLink.Browse("MPREb_9nqEki4ZDpp"), YoutubeLinks.parse("https://music.youtube.com/browse/MPREb_9nqEki4ZDpp"))
    }

    @Test fun rejects_foreign_and_garbage() {
        assertNull(YoutubeLinks.parse("https://example.com/watch?v=$id"))
        assertNull(YoutubeLinks.parse("https://evilyoutube.com/watch?v=$id"))
        assertNull(YoutubeLinks.parse("daft punk one more time"))
        assertNull(YoutubeLinks.parse(""))
        assertNull(YoutubeLinks.parse(null))
        assertNull(YoutubeLinks.parse("https://www.youtube.com/watch?v=short"))
        assertNull(YoutubeLinks.parse("https://www.youtube.com/"))
    }

    @Test fun videoIdOrSelf_keeps_unknown_strings() {
        assertEquals(id, YoutubeLinks.videoIdOrSelf("https://youtu.be/$id"))
        assertEquals("weird", YoutubeLinks.videoIdOrSelf(" weird "))
    }
}
