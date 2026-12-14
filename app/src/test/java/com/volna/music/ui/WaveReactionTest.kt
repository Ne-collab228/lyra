package com.volna.music.ui

import com.volna.music.domain.model.LikeStatus
import com.volna.music.ui.screens.home.WaveReaction
import com.volna.music.ui.screens.home.waveReaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Карточка волны реагирует только на смену оценки того же трека, а не на смену трека или первое наблюдение. */
class WaveReactionTest {
    @Test fun firstObservationIsSilent() = assertNull(waveReaction(null, "a", LikeStatus.LIKE))
    @Test fun likeOfSameTrackPops() = assertEquals(WaveReaction.Like, waveReaction("a" to LikeStatus.NONE, "a", LikeStatus.LIKE))
    @Test fun dislikeOfSameTrackFades() = assertEquals(WaveReaction.Dislike, waveReaction("a" to LikeStatus.NONE, "a", LikeStatus.DISLIKE))
    @Test fun likeToDislikeIsDislike() = assertEquals(WaveReaction.Dislike, waveReaction("a" to LikeStatus.LIKE, "a", LikeStatus.DISLIKE))
    @Test fun unlikeIsSilent() = assertNull(waveReaction("a" to LikeStatus.LIKE, "a", LikeStatus.NONE))
    @Test fun trackChangeIsSilentEvenIfLiked() = assertNull(waveReaction("a" to LikeStatus.NONE, "b", LikeStatus.LIKE))
    @Test fun unchangedIsSilent() = assertNull(waveReaction("a" to LikeStatus.LIKE, "a", LikeStatus.LIKE))
    @Test fun noTrackIsSilent() = assertNull(waveReaction("a" to LikeStatus.NONE, null, LikeStatus.NONE))
}
