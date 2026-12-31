package com.volna.music.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder

/**
 * Заменить не играющий элемент очереди, не сбив порядок перемешивания: [ExoPlayer.replaceMediaItem] сам по себе
 * ставит новый элемент в случайное место этого порядка.
 */
@OptIn(UnstableApi::class)
internal fun ExoPlayer.replaceKeepingOrder(index: Int, item: MediaItem) {
    val order = if (shuffleModeEnabled) shuffledIndices() else null
    replaceMediaItem(index, item)
    if (order != null && order.size == mediaItemCount) setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, System.nanoTime()))
}

internal fun Player.shuffledIndices(): IntArray {
    val timeline = currentTimeline
    val out = ArrayList<Int>(timeline.windowCount)
    var i = timeline.getFirstWindowIndex(true)
    while (i != C.INDEX_UNSET) {
        out += i
        i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
    }
    return out.toIntArray()
}
