package com.volna.music.data.stream

import com.volna.music.domain.ClipSegment
import com.volna.music.domain.ClipStream
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal object ClipJson {
    fun video(id: String, type: String?, length: String = "3:20"): String {
        val cfg = type?.let { ""","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"$it"}}""" }.orEmpty()
        return """{"videoId":"$id","lengthText":{"runs":[{"text":"$length"}]},"navigationEndpoint":{"watchEndpoint":{"videoId":"$id"$cfg}}}"""
    }

    fun single(id: String, type: String?) = """{"playlistPanelVideoRenderer":${video(id, type)}}"""

    fun pair(primary: String, other: String, segmentMap: String? = null) =
        """{"playlistPanelVideoWrapperRenderer":{"primaryRenderer":{"playlistPanelVideoRenderer":$primary},
           "counterpart":[{"counterpartRenderer":{"playlistPanelVideoRenderer":$other}${segmentMap?.let { ",\"segmentMap\":$it" }.orEmpty()}}]}}"""

    fun next(vararg entries: String) = Json.parseToJsonElement(
        """{"contents":{"playlistPanelRenderer":{"contents":[${entries.joinToString(",")}]}}}""",
    )

    fun segment(primary: Long, other: Long, duration: Long) =
        """{"primaryVideoStartTimeMilliseconds":"$primary","counterpartVideoStartTimeMilliseconds":"$other","durationMilliseconds":"$duration"}"""

    fun row(id: String, title: String, artist: String, length: String, type: String = ClipTypes.OMV) =
        """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},
           "overlay":{"x":{"watchEndpoint":{"videoId":"$id","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"$type"}}}}},
           "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},
             {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$artist"},{"text":" • "},{"text":"10 млн просмотров"},{"text":" • "},{"text":"$length"}]}}}]}}"""

    fun search(vararg rows: String) = Json.parseToJsonElement("""{"contents":[${rows.joinToString(",")}]}""")
}

class ClipMatchTest {
    private val atv = ClipTypes.ATV
    private val omv = ClipTypes.OMV

    private fun track(title: String, artist: String = "The Weeknd", ms: Long = 200_000) =
        Track("song", title, listOf(ArtistRef(null, artist)), durationMs = ms)

    @Test fun pairWithSegmentMap() {
        val map = """{"segment":[${ClipJson.segment(0, 12_000, 100_000)},${ClipJson.segment(100_000, 130_000, 100_000)}]}"""
        val info = ClipPairs.parse(ClipJson.next(ClipJson.pair(ClipJson.video("song", atv), ClipJson.video("clip", omv, "4:22"), map)), "song")
        assertEquals(atv, info.selfType)
        assertEquals("clip", info.pair!!.videoId)
        assertEquals(listOf(ClipSegment(0, 12_000, 100_000), ClipSegment(100_000, 130_000, 100_000)), info.pair!!.segments)
    }

    @Test fun pairSidesSwappedWhenWePlayTheCounterpart() {
        val map = """{"segment":[${ClipJson.segment(12_000, 0, 100_000)}]}"""
        val info = ClipPairs.parse(ClipJson.next(ClipJson.pair(ClipJson.video("clip", omv), ClipJson.video("song", atv), map)), "song")
        assertEquals("clip", info.pair!!.videoId)
        assertEquals(listOf(ClipSegment(0, 12_000, 100_000)), info.pair!!.segments)
    }

    @Test fun pairWithoutSegmentMapIsExactOnlyWithSameLength() {
        val same = ClipPairs.parse(ClipJson.next(ClipJson.pair(ClipJson.video("song", atv), ClipJson.video("clip", omv, "3:22"))), "song")
        assertEquals("clip", same.pair!!.videoId)
        assertTrue(same.pair!!.segments.isEmpty())
        assertFalse(same.pair!!.loose)
        val longer = ClipPairs.parse(ClipJson.next(ClipJson.pair(ClipJson.video("song", atv), ClipJson.video("clip", omv, "4:22"))), "song")
        assertEquals(ClipCandidate("clip", loose = true), longer.pair)
    }

    @Test fun unreadableSegmentMapIsLooseAndStaticCounterpartIsNotAClip() {
        for (map in listOf("""{"segment":[{"foo":"1"}]}""", """{}""", """{"segment":[${ClipJson.segment(0, 0, 9)},{"foo":"1"}]}""")) {
            val broken = ClipPairs.parse(ClipJson.next(ClipJson.pair(ClipJson.video("song", atv), ClipJson.video("clip", omv, "4:22"), map)), "song")
            assertEquals(ClipCandidate("clip", loose = true), broken.pair)
        }
        val still = ClipPairs.parse(ClipJson.next(ClipJson.pair(ClipJson.video("song", atv), ClipJson.video("art", atv))), "song")
        assertNull(still.pair)
    }

    @Test fun singleEntryGivesTypeOnlyAndForeignPairIsIgnored() {
        assertEquals(omv, ClipPairs.parse(ClipJson.next(ClipJson.single("song", omv)), "song").selfType)
        val other = ClipPairs.parse(ClipJson.next(ClipJson.single("song", atv), ClipJson.pair(ClipJson.video("x", atv), ClipJson.video("y", omv))), "song")
        assertNull(other.pair)
        assertNull(ClipPairs.parse(ClipJson.next(), "song").selfType)
    }

    @Test fun titlesKeepVersionMarksAndDropDecoration() {
        fun n(t: String) = ClipTitles.normalize(t, listOf("The Weeknd"))
        assertEquals("blinding lights", n("The Weeknd - Blinding Lights (Official Music Video)"))
        assertEquals("blinding lights", n("Blinding Lights [Official Video] [4K]"))
        assertEquals("blinding lights", n("Blinding Lights | Премьера клипа 2024"))
        assertEquals("blinding lights", n("Blinding Lights (feat. Someone)"))
        assertEquals("video games", n("Video Games"))
        assertEquals("solta slowed", n("𝙎𝙊𝙇𝙏𝘼 (𝙎𝙡𝙤𝙬𝙚𝙙)"))
        assertEquals("song remix", n("Song feat. Guest (Remix)"))
        val versions = listOf(
            "Solta", "Solta (Slowed)", "Solta (Super Slowed)", "Solta (Ultra Slowed)", "Solta (Sped Up)", "Solta (Remix)",
            "Solta (Live)", "Solta (Nightcore)", "Solta (Cover)", "Solta (Lyric Video)", "Solta (Official Audio)", "Solta (Visualizer)",
            "Solta (Part 2)", "Solta - Slowed + Reverb",
        ).map(::n)
        assertEquals(versions.size, versions.toSet().size)
    }

    @Test fun artistsMatchByWholeName() {
        assertTrue(ClipTitles.sameArtist("The Weeknd", listOf("The Weeknd")))
        assertTrue(ClipTitles.sameArtist("Miyagi", listOf("Miyagi & Andy Panda")))
        assertTrue(ClipTitles.sameArtist("MiyaGi & Эндшпиль", listOf("MiyaGi", "Эндшпиль")))
        assertFalse(ClipTitles.sameArtist("Queen", listOf("Queens of the Stone Age")))
        assertFalse(ClipTitles.sameArtist("Rick Astley", listOf("Rick Astley Tribute")))
        assertFalse(ClipTitles.sameArtist("Кино", emptyList()))
    }

    @Test fun picksOnlyOfficialSameVersionSameArtistSameLength() {
        fun pick(vararg rows: String, t: Track = track("Blinding Lights")) = ClipSearch.pick(t, ClipSearch.parse(ClipJson.search(*rows)))?.videoId
        assertEquals("ok", pick(ClipJson.row("ok", "Blinding Lights (Official Video)", "The Weeknd", "3:22")))
        assertNull(pick(ClipJson.row("long", "Blinding Lights", "The Weeknd", "4:23")))
        assertNull(pick(ClipJson.row("ugc", "Blinding Lights", "The Weeknd", "3:20", "MUSIC_VIDEO_TYPE_UGC")))
        assertNull(pick(ClipJson.row("other", "Blinding Lights", "Teddy Swims", "3:20")))
        assertNull(pick(ClipJson.row("lyr", "Blinding Lights (Lyric Video)", "The Weeknd", "3:20")))
        assertNull(pick(ClipJson.row("remix", "Blinding Lights (Remix)", "The Weeknd", "3:20")))
        assertNull(pick(ClipJson.row("orig", "Solta", "NXGHT!", "2:00"), t = track("Solta (Slowed)", "NXGHT!", 120_000)))
        assertNull(pick(ClipJson.row("slow", "Solta (Slowed)", "NXGHT!", "2:00"), t = track("Solta (Super Slowed)", "NXGHT!", 120_000)))
        assertNull(pick(ClipJson.row("song", "Blinding Lights", "The Weeknd", "3:20")))
        assertEquals(
            "near",
            pick(ClipJson.row("far", "Blinding Lights", "The Weeknd", "3:23"), ClipJson.row("near", "Blinding Lights", "The Weeknd", "3:20")),
        )
    }

    @Test fun looseSearchKeepsEveryRuleExceptLength() {
        fun loose(vararg rows: String, t: Track = track("Blinding Lights")) =
            ClipSearch.pickLoose(t, ClipSearch.parse(ClipJson.search(*rows))).map { it.videoId }
        assertEquals(listOf("clip"), loose(ClipJson.row("clip", "Blinding Lights (Official Video)", "The Weeknd", "4:22")))
        assertEquals(emptyList<String>(), loose(ClipJson.row("teaser", "Blinding Lights", "The Weeknd", "0:30")))
        assertEquals(emptyList<String>(), loose(ClipJson.row("teaser2", "Blinding Lights (Teaser)", "The Weeknd", "3:00")))
        assertEquals(emptyList<String>(), loose(ClipJson.row("hour", "Blinding Lights", "The Weeknd", "1:00:00")))
        assertEquals(emptyList<String>(), loose(ClipJson.row("live", "Blinding Lights (Live at Wembley)", "The Weeknd", "4:00")))
        assertEquals(emptyList<String>(), loose(ClipJson.row("other", "Blinding Lights", "Teddy Swims", "4:22")))
        assertEquals(emptyList<String>(), loose(ClipJson.row("ugc", "Blinding Lights", "The Weeknd", "4:22", "MUSIC_VIDEO_TYPE_UGC")))
        for (mark in listOf("Lyric Video", "Official Audio", "Visualizer", "Sped Up", "Remix", "Cover", "Nightcore")) {
            assertEquals(mark, emptyList<String>(), loose(ClipJson.row("v", "Blinding Lights ($mark)", "The Weeknd", "4:00")))
        }
        assertEquals(emptyList<String>(), loose(ClipJson.row("plain", "Solta", "NXGHT!", "3:00"), t = track("Solta (Slowed)", "NXGHT!", 180_000)))
        // ближайшие по длине — первыми
        assertEquals(
            listOf("near", "far"),
            loose(ClipJson.row("far", "Blinding Lights", "The Weeknd", "4:50"), ClipJson.row("near", "Blinding Lights", "The Weeknd", "4:22")),
        )
        // длина песни неизвестна: только разумные пределы
        val unknown = Track("song", "Blinding Lights", listOf(ArtistRef(null, "The Weeknd")))
        assertEquals(
            listOf("ok"),
            loose(
                ClipJson.row("short", "Blinding Lights", "The Weeknd", "0:20"), ClipJson.row("ok", "Blinding Lights", "The Weeknd", "4:22"),
                ClipJson.row("long", "Blinding Lights", "The Weeknd", "40:00"), t = unknown,
            ),
        )
    }

    @Test fun looseClipFollowsTrackAndLoops() {
        val clip = ClipStream(
            "song", "clip", "u", 136, "video/mp4", 1280, 720, contentLength = 1, durationMs = 90_000, expiresAtMs = 0, loose = true,
        )
        assertEquals(0L, clip.clipPositionMs(0))
        assertEquals(89_999L, clip.clipPositionMs(89_999))
        assertEquals(0L, clip.clipPositionMs(90_000))
        assertEquals(20_000L, clip.clipPositionMs(200_000))
        assertNull(clip.clipPositionMs(-1))
        assertEquals(200_000L, clip.copy(durationMs = null).clipPositionMs(200_000))
        // точный клип по кругу не идёт
        assertNull(clip.copy(loose = false).clipPositionMs(200_000))
    }

    @Test fun formatPreference() {
        fun v(itag: Int, codec: String, w: Int, h: Int, br: Int = 900_000, muxed: Boolean = false) = PlayerFormat(
            itag, (if (codec.startsWith("avc") || codec.startsWith("av01")) "video/mp4" else "video/webm") + "; codecs=\"$codec\"",
            "u$itag", averageBitrate = br, contentLength = 1_000, width = w, height = h, muxed = muxed,
        )
        val avc = "avc1.64001F"
        val av1 = "av01.0.05M.08"
        assertEquals(136, ClipFormats.pick(listOf(v(137, avc, 1920, 1080), v(398, av1, 1280, 720), v(247, "vp9", 1280, 720), v(136, avc, 1280, 720)))!!.itag)
        assertEquals(247, ClipFormats.pick(listOf(v(398, av1, 1280, 720), v(247, "vp9", 1280, 720), v(135, avc, 854, 480)))!!.itag)
        assertEquals(398, ClipFormats.pick(listOf(v(398, av1, 1280, 720)))!!.itag)
        assertEquals(135, ClipFormats.pick(listOf(v(137, avc, 1920, 1080), v(135, avc, 854, 480), v(134, avc, 640, 360)))!!.itag)
        assertNull(ClipFormats.pick(listOf(v(133, avc, 426, 240), v(18, avc, 640, 360, muxed = true), v(334, "vp9.2", 1280, 720))))
        // вертикальный клип: ограничена короткая сторона
        assertEquals(136, ClipFormats.pick(listOf(v(137, avc, 1080, 1920), v(136, avc, 720, 1280), v(135, avc, 480, 854)))!!.itag)
        assertEquals(134, ClipFormats.pick(listOf(v(134, avc, 640, 266)))!!.itag)
        assertNull(ClipFormats.pick(listOf(PlayerFormat(140, "audio/mp4", "u"))))
    }

    @Test fun staticPictureByBitrate() {
        fun v(w: Int, h: Int, br: Int, codec: String = "avc1") =
            PlayerFormat(136, "video/mp4; codecs=\"$codec\"", "u", averageBitrate = br.takeIf { it > 0 }, width = w, height = h)
        // замеры: обложки, «official audio» и настоящие клипы
        for (br in listOf(47_000, 141_000, 208_000)) assertTrue(ClipFormats.isStatic(v(720, 720, br), 200_000))
        assertTrue(ClipFormats.isStatic(v(1280, 720, 75_000), 200_000))
        for (br in listOf(255_000, 577_000, 993_000)) assertFalse(ClipFormats.isStatic(v(1280, 720, br), 200_000))
        assertFalse(ClipFormats.isStatic(v(720, 720, 600_000), 200_000))
        assertFalse(ClipFormats.isStatic(v(1280, 720, 138_000, "av01"), 200_000))
        assertFalse(ClipFormats.isStatic(v(1280, 720, 0), 200_000))
        assertTrue(ClipFormats.isStatic(v(1280, 720, 0).copy(contentLength = 1_800_000), 200_000))
        assertNotEquals(true, ClipFormats.isStatic(v(0, 0, 10), null))
    }
}
