package com.volna.music.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.MimeTypes
import com.volna.music.data.stream.PlayerFormat
import com.volna.music.data.stream.QualityMapper
import com.volna.music.domain.model.AudioQuality
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueLogicTest {
    @After fun reset() { QualityMapper.opusEnabled = true }

    @Test fun `deferred skip resolves target by id after the queue shifted`() {
        val before = listOf("a", "b", "c", "d")
        assertEquals(3, QueueLogic.resolveIndex(before, "d", 3))
        // за время ожидания удалили «b» (dropUpcomingWave), «d» сместился на индекс 2: старый индекс 3 уже недействителен
        val after = listOf("a", "c", "d")
        assertEquals(2, QueueLogic.resolveIndex(after, "d", 3))
        assertNull("трека больше нет", QueueLogic.resolveIndex(listOf("a", "c"), "d", 3))
    }

    @Test fun `duplicates resolve to the nearest index`() {
        assertEquals(4, QueueLogic.resolveIndex(listOf("x", "a", "b", "c", "x"), "x", 5))
        assertEquals(0, QueueLogic.resolveIndex(listOf("x", "a", "b", "c", "x"), "x", 0))
    }

    @Test fun `upcoming disliked indices are only ahead of the current one`() {
        val ids = listOf("a", "bad", "c", "bad", "d")
        assertEquals(listOf(3), QueueLogic.upcomingIndices(ids, 1, "bad"))
        assertEquals(listOf(1, 3), QueueLogic.upcomingIndices(ids, 0, "bad"))
    }

    @Test fun `opus decoder failure triggers aac retry, other errors do not`() {
        assertTrue(QueueLogic.isOpusDecoderFailure(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, MimeTypes.AUDIO_OPUS, null))
        assertTrue(QueueLogic.isOpusDecoderFailure(PlaybackException.ERROR_CODE_DECODING_FAILED, null, "opus"))
        assertFalse(QueueLogic.isOpusDecoderFailure(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, MimeTypes.AUDIO_AAC, "aac"))
        assertFalse(QueueLogic.isOpusDecoderFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, MimeTypes.AUDIO_OPUS, "opus"))
    }

    @Test fun `quality mapper falls back to aac when opus is disabled`() {
        val formats = listOf(
            PlayerFormat(itag = 140, mimeType = "audio/mp4; codecs=\"mp4a.40.2\"", url = "https://g/140", bitrate = 130_000),
            PlayerFormat(itag = 251, mimeType = "audio/webm; codecs=\"opus\"", url = "https://g/251", bitrate = 160_000),
        )
        assertEquals(251, QualityMapper.pick(formats, AudioQuality.HIGH)!!.itag)
        QualityMapper.opusEnabled = false
        assertEquals(140, QualityMapper.pick(formats, AudioQuality.HIGH)!!.itag)
        assertEquals(140, QualityMapper.pick(formats, AudioQuality.NORMAL)!!.itag)
    }
}
