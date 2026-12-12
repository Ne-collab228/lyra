package com.volna.music.player

import androidx.media3.session.CommandButton
import com.volna.music.domain.model.LikeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LikeButtonsTest {
    @Test fun `both buttons expose overflow slot and keep secondary slots`() {
        val b = LikeButtons.build(LikeStatus.NONE)
        assertEquals(2, b.size)
        b.forEach { assertTrue(it.slots.contains(CommandButton.SLOT_OVERFLOW)) }
        assertTrue(b[0].slots.contains(CommandButton.SLOT_BACK_SECONDARY))
        assertTrue(b[1].slots.contains(CommandButton.SLOT_FORWARD_SECONDARY))
    }

    @Test fun `icons follow like status`() {
        assertEquals(CommandButton.ICON_THUMB_UP_FILLED, LikeButtons.build(LikeStatus.LIKE)[1].icon)
        assertEquals(CommandButton.ICON_THUMB_UP_UNFILLED, LikeButtons.build(LikeStatus.NONE)[1].icon)
        assertEquals(CommandButton.ICON_THUMB_DOWN_FILLED, LikeButtons.build(LikeStatus.DISLIKE)[0].icon)
    }

    /** Платформенный слой Media3 (package-private) должен отдать обе кнопки. */
    @Test fun `platform custom layout contains both buttons`() {
        val m = CommandButton::class.java.declaredMethods.first { it.name == "getCustomLayoutFromMediaButtonPreferences" }
        m.isAccessible = true
        val layout = m.invoke(null, LikeButtons.build(LikeStatus.NONE), false, false, 5) as List<*>
        assertEquals(2, layout.size)
    }
}
