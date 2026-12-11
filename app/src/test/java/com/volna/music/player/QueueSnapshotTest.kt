package com.volna.music.player

import com.volna.music.domain.QueueSource
import com.volna.music.domain.RepeatMode
import com.volna.music.domain.WaveActivity
import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QueueSnapshotTest {
    @get:Rule val tmp = TemporaryFolder()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

    private val t1 = Track("v1", "Песня", listOf(ArtistRef("UC1", "Артист"), ArtistRef(null, "Гость")), AlbumRef("MPRE1", "Альбом"), 123_000, "https://x/y.jpg", true, false, "sv", LikeStatus.LIKE)
    private val t2 = Track("v2", "Two")

    @Test fun `snapshot survives a file round trip`() {
        val store = QueueSnapshotStore(tmp.root.resolve("p/queue.json"), json)
        val ws = WaveSettings(WaveActivity.WORK, WaveCharacter.DISCOVER, null, null)
        store.save(QueueSnapshot.of(listOf(t1, t2), 1, 42_000, true, RepeatMode.ALL, QueueSource.Wave(WaveSeed.ByTrack(t1)), ws))
        val s = store.load()!!
        assertEquals(listOf(t1, t2), s.toTracks())
        assertEquals(1, s.index)
        assertEquals(42_000, s.positionMs)
        assertEquals(true, s.shuffle)
        assertEquals(RepeatMode.ALL, s.toRepeat())
        assertEquals(QueueSource.Wave(WaveSeed.ByTrack(t1)), s.toSource())
        assertEquals(ws, s.toWaveSettings())
    }

    @Test fun `all queue sources round trip`() {
        val sources = listOf(
            QueueSource.Wave(WaveSeed.MyWave), QueueSource.Wave(WaveSeed.ByArtist("a", "n")),
            QueueSource.Wave(WaveSeed.ByAlbum("al", "t")), QueueSource.Wave(WaveSeed.ByPlaylist("p", "t")),
            QueueSource.Album("1"), QueueSource.Playlist("2"), QueueSource.Liked, QueueSource.Downloads, QueueSource.Search, QueueSource.Other,
        )
        sources.forEach { assertEquals(it, SourceDto.of(it).toSource()) }
    }

    @Test fun `missing or corrupt file gives null, empty queue is not restored`() {
        val f = tmp.root.resolve("queue.json")
        val store = QueueSnapshotStore(f, json)
        assertNull(store.load())
        f.writeText("{broken")
        assertNull(store.load())
        store.save(QueueSnapshot())
        assertNull(store.load())
    }

    @Test fun `unknown enum values degrade to defaults`() {
        val s = QueueSnapshot(listOf(TrackDto.of(t2)), repeat = "WHAT", wave = WaveSettingsDto(activity = "NOPE", character = "ZZ"))
        assertEquals(RepeatMode.OFF, s.toRepeat())
        assertEquals(WaveSettings(), s.toWaveSettings())
    }
}
