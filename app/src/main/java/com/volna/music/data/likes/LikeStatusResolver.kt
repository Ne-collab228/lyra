package com.volna.music.data.likes

import com.volna.music.di.AppScope
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.MusicRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Для трека с неизвестным статусом спрашивает YouTube (`next` → likeButtonRenderer) и кладёт ответ в [LikeStateStore].
 * Не чаще одного успешного запроса на трек, только для вошедшего пользователя, в фоне (воспроизведение не ждёт).
 */
@Singleton
class LikeStatusResolver @Inject constructor(
    private val music: MusicRepository,
    private val store: LikeStateStore,
    private val auth: AuthRepository,
    @AppScope private val scope: CoroutineScope,
) {
    fun ensure(videoId: String) {
        if (auth.state.value !is AuthState.LoggedIn) return
        if (store.get(videoId) != null) return
        if (!store.markRequested(videoId)) return
        val epoch = store.epoch
        scope.launch {
            try {
                val status = music.likeStatusOf(videoId)
                if (status != null) store.recordParsed(videoId, status, ifEpoch = epoch)
                else if (epoch != store.epoch) Unit // аккаунт сменился: пометка уже сброшена
            } catch (e: CancellationException) {
                store.unmarkRequested(videoId); throw e
            } catch (e: Exception) {
                store.unmarkRequested(videoId) // сбой сети: разрешим повтор при следующем показе трека
            }
        }
    }
}
