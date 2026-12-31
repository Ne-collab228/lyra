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

/**
 * Заменить играющий (стоящий текущим) элемент элементом с другим URI. [replaceMediaItem] тогда работает как «добавить и
 * удалить», и при перемешивании или «повторять один» ExoPlayer уходит на другой трек: на время замены оба выключены.
 * Новый элемент остаётся текущим, с начала; порядок перемешивания прежний.
 */
@OptIn(UnstableApi::class)
internal fun ExoPlayer.replaceCurrent(item: MediaItem) {
    val index = currentMediaItemIndex
    val shuffle = shuffleModeEnabled
    val repeat = repeatMode
    val order = shuffledIndices()
    shuffleModeEnabled = false
    repeatMode = Player.REPEAT_MODE_OFF
    replaceMediaItem(index, item)
    seekTo(index, 0L)
    if (order.size == mediaItemCount) setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, System.nanoTime()))
    repeatMode = repeat
    shuffleModeEnabled = shuffle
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
