package com.volna.music.data.likes

import com.volna.music.di.AppScope
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Единый источник правды о лайках известных аккаунту треков (videoId → статус).
 *
 * Наполняется: списком «Понравившихся» YouTube ([beginLikedPass]/[applyLikedPage]/[completeLikedPass]),
 * любым распарсенным `likeStatus` ([recordParsed]), оценками пользователя ([recordRated], оптимистично и после ответа сервера)
 * и точечным запросом `next` ([LikeStatusResolver]). Статус трека: [resolve] = хранилище → поле трека → NONE.
 * Живёт в памяти: после перезапуска наполняется синхронизацией; при выходе/смене аккаунта очищается.
 */
@Singleton
class LikeStateStore internal constructor(
    private val clock: () -> Long,
    private val ratedGraceMs: Long,
) {
    @Inject constructor(auth: AuthRepository, @AppScope scope: CoroutineScope) : this(System::currentTimeMillis, RATED_GRACE_MS) {
        scope.launch {
            var prev: String? = null
            auth.state.collect { st ->
                val key = (st as? AuthState.LoggedIn)?.let { auth.sessionKey ?: "${it.account.email}|${it.account.pageId}|${it.account.name}" }
                if (prev != null && prev != key) clear()
                prev = key
            }
        }
    }

    private class Entry(val status: LikeStatus, val at: Long, val rated: Boolean)

    private val lock = Any()
    private var entries = HashMap<String, Entry>()
    private val requested = HashSet<String>()

    private val _statuses = MutableStateFlow<Map<String, LikeStatus>>(emptyMap())
    /** Снимок известных статусов; наблюдайте, чтобы UI обновлялся. */
    val statuses: StateFlow<Map<String, LikeStatus>> = _statuses.asStateFlow()

    /** Растёт при [clear]: асинхронный результат, начатый до очистки, отбрасывается. */
    @Volatile var epoch: Int = 0
        private set

    fun get(videoId: String): LikeStatus? = _statuses.value[videoId]

    /** Хранилище → поле трека → NONE (поле трека всегда непусто, NONE — значение по умолчанию). */
    fun resolve(track: Track): LikeStatus = get(track.videoId) ?: track.likeStatus

    private fun publish() { _statuses.value = entries.mapValues { it.value.status } }

    /** Оценка пользователя (оптимистичная, подтверждённая, откат) — всегда перезаписывает. */
    fun recordRated(videoId: String, status: LikeStatus) = synchronized(lock) {
        entries[videoId] = Entry(status, clock(), rated = true)
        publish()
    }

    /**
     * Статус, встреченный в ответе YouTube. Не затирает оценку пользователя, поставленную только что
     * (ответ мог быть запрошен до неё). [ifEpoch] — отбросить результат, если аккаунт успел смениться.
     */
    fun recordParsed(videoId: String, status: LikeStatus, ifEpoch: Int? = null) = synchronized(lock) {
        if (ifEpoch != null && ifEpoch != epoch) return@synchronized
        val old = entries[videoId]
        if (old != null && old.rated && clock() - old.at < ratedGraceMs) return@synchronized
        if (old != null && old.status == status) return@synchronized
        entries[videoId] = Entry(status, clock(), rated = false)
        publish()
    }

    /** Помечает трек как «запрос статуса уже делали» (один запрос на трек); false — уже помечен. */
    fun markRequested(videoId: String): Boolean = synchronized(lock) { requested.add(videoId) }
    fun unmarkRequested(videoId: String) { synchronized(lock) { requested.remove(videoId) } }

    // ───────── полный/частичный список лайков аккаунта ─────────

    class LikedPass internal constructor(internal val startedAt: Long) {
        internal val ids = HashSet<String>()
    }

    fun beginLikedPass(): LikedPass = LikedPass(clock())

    /** Страница списка «Понравившихся»: все её треки — LIKE (кроме оценённых пользователем уже во время загрузки). */
    fun applyLikedPage(pass: LikedPass, videoIds: Collection<String>) = synchronized(lock) {
        var changed = false
        for (id in videoIds) {
            pass.ids += id
            val old = entries[id]
            if (old != null && old.at >= pass.startedAt) continue
            if (old?.status == LikeStatus.LIKE) continue
            entries[id] = Entry(LikeStatus.LIKE, clock(), rated = false)
            changed = true
        }
        if (changed) publish()
    }

    /**
     * Список загружен целиком: лайки, которых в нём нет (сняты в YouTube), становятся NONE.
     * Пустой список не считается — нераспознанный ответ не должен снимать все лайки.
     */
    fun completeLikedPass(pass: LikedPass) = synchronized(lock) {
        if (pass.ids.isEmpty()) return@synchronized
        var changed = false
        for ((id, e) in entries.entries.toList()) {
            if (e.status == LikeStatus.LIKE && id !in pass.ids && e.at < pass.startedAt) {
                entries[id] = Entry(LikeStatus.NONE, clock(), rated = false)
                changed = true
            }
        }
        if (changed) publish()
    }

    /** Выход/смена аккаунта. */
    fun clear() = synchronized(lock) {
        epoch++
        entries = HashMap()
        requested.clear()
        publish()
    }

    companion object {
        const val RATED_GRACE_MS = 60_000L
        /** Для тестов. */
        internal fun forTest(clock: () -> Long = System::currentTimeMillis, ratedGraceMs: Long = RATED_GRACE_MS) = LikeStateStore(clock, ratedGraceMs)
    }
}
