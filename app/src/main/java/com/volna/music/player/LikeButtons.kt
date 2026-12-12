package com.volna.music.player

import android.os.Bundle
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import com.google.common.collect.ImmutableList
import com.volna.music.domain.model.LikeStatus

/**
 * Кнопки «Не нравится»/«Нравится» для media button preferences.
 * Media3 для платформенной сессии и уведомления (getCustomLayoutFromMediaButtonPreferences) берёт только слоты
 * BACK/FORWARD/OVERFLOW, поэтому к *_SECONDARY (Android Auto/Wear) добавлен SLOT_OVERFLOW: prev/next не заменяются.
 */
object LikeButtons {
    fun build(like: LikeStatus): ImmutableList<CommandButton> {
        val dislike = CommandButton.Builder(
            if (like == LikeStatus.DISLIKE) CommandButton.ICON_THUMB_DOWN_FILLED else CommandButton.ICON_THUMB_DOWN_UNFILLED,
        ).setDisplayName("Не нравится").setSessionCommand(SessionCommand(PlayerControllerImpl.ACTION_DISLIKE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW).build()
        val likeBtn = CommandButton.Builder(
            if (like == LikeStatus.LIKE) CommandButton.ICON_THUMB_UP_FILLED else CommandButton.ICON_THUMB_UP_UNFILLED,
        ).setDisplayName("Нравится").setSessionCommand(SessionCommand(PlayerControllerImpl.ACTION_LIKE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW).build()
        return ImmutableList.of(dislike, likeBtn)
    }
}
