package com.volna.music.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Подмена клипа на песню в очереди ExoPlayer: играющий трек и порядок перемешивания не меняются. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueReplaceTest {
    private fun item(id: String) = MediaItem.Builder().setMediaId(id).setUri("volna://$id").build()

    @Test fun replacingKeepsCurrentAndShuffleOrder() {
        val player = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext<Context>()).build()
        try {
            player.setMediaItems((0 until 8).map { item("t$it") }, 2, 0L)
            player.shuffleModeEnabled = true
            val order = intArrayOf(5, 2, 7, 0, 3, 6, 1, 4)
            player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, 1L))
            repeat(3) { i ->
                val next = player.nextMediaItemIndex
                player.replaceKeepingOrder(next, item("song$i"))
                assertArrayEquals(order, player.shuffledIndices())
                assertEquals(2, player.currentMediaItemIndex)
                assertEquals("t2", player.currentMediaItem!!.mediaId)
                assertEquals(next, player.nextMediaItemIndex)
                assertEquals("song$i", player.getMediaItemAt(next).mediaId)
            }
            player.shuffleModeEnabled = false
            player.replaceKeepingOrder(3, item("straight"))
            assertEquals("straight", player.getMediaItemAt(3).mediaId)
            assertEquals(8, player.mediaItemCount)
        } finally {
            player.release()
        }
    }
}
