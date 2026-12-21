package com.volna.music.player

import com.volna.music.domain.WaveEngine
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Доступ питателя к очереди плеера (реализует контроллер; в тестах — фейк). */
interface WaveQueue {
    /** Сколько треков волны уже стоит в очереди после текущего. */
    fun ahead(): Int
    fun append(tracks: List<Track>)
}

/**
 * Pull-модель волны (docs/research/wave.md): в плеере не больше [maxAhead] следующих треков;
 * при переходе на новый трек [refill] дозапрашивает [WaveEngine.next].
 *
 * Лишние треки, которые вернул `start`, не теряются, а ждут в буфере. Устаревшие ответы (после
 * перезапуска/остановки волны) отбрасываются по номеру поколения. Все методы вызываются из одного
 * потока (главного) — как и [WaveQueue].
 */
class WaveFeeder(
    private val engine: WaveEngine,
    private val scope: CoroutineScope,
    private val queue: WaveQueue,
    val maxAhead: Int = 2,
    private val onError: (Throwable) -> Unit = {},
) {
    private val buffer = ArrayDeque<Track>()
    private var generation = 0
    private var job: Job? = null
    private var seed: WaveSeed? = null
    private var settings: WaveSettings = WaveSettings()
    private var restarted = false

    var active = false
        private set

    /** Запуск волны: возвращает треки для начала очереди (текущий + до [maxAhead] следующих). */
    suspend fun start(seed: WaveSeed, settings: WaveSettings): List<Track> {
        stopInternal(notifyEngine = false)
        this.seed = seed
        this.settings = settings
        val gen = ++generation
        val first = engine.start(seed, settings)
        if (gen != generation) throw CancellationException("Волна перезапущена")
        require(first.isNotEmpty()) { "Волна не вернула ни одного трека" }
        active = true
        restarted = true
        val initial = first.take(1 + maxAhead)
        buffer.clear()
        buffer.addAll(first.drop(initial.size))
        return initial
    }

    /** Восстановление после перезапуска процесса: очередь уже есть, движок мог потерять сессию. */
    fun resume(seed: WaveSeed, settings: WaveSettings) {
        stopInternal(notifyEngine = false)
        this.seed = seed
        this.settings = settings
        active = true
        restarted = false
        generation++
        buffer.clear()
    }

    fun updateSettings(settings: WaveSettings) { this.settings = settings }

    /** Дозапрос до [maxAhead] треков. Безопасно вызывать часто: одновременно выполняется один запрос. */
    fun refill() {
        if (!active || job?.isActive == true) return
        val gen = generation
        job = scope.launch {
            while (active && gen == generation) {
                val need = maxAhead - queue.ahead()
                if (need <= 0) break
                val got = try {
                    fetch(need)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    onError(e)
                    break
                }
                if (gen != generation || !active) return@launch
                if (got.isEmpty()) break
                queue.append(got)
            }
        }
    }

    /**
     * «Следующий» должен быть возможен всегда: если впереди пусто — дождаться/выполнить запрос.
     * @return true, если в очереди после текущего теперь есть трек.
     */
    suspend fun ensureNext(): Boolean {
        if (!active) return queue.ahead() > 0
        job?.join()
        if (queue.ahead() > 0) return true
        val gen = generation
        val got = try {
            fetch(1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onError(e)
            return false
        }
        if (gen != generation || !active) return false
        if (got.isNotEmpty()) queue.append(got)
        return queue.ahead() > 0
    }

    fun stop() = stopInternal(notifyEngine = true)

    private fun stopInternal(notifyEngine: Boolean) {
        val wasActive = active
        active = false
        generation++
        job?.cancel()
        job = null
        buffer.clear()
        if (notifyEngine && wasActive) runCatching { engine.stop() }
    }

    /**
     * Треки для очереди плеера. Всё, что уходит в плеер (включая треки, ждавшие в [buffer]), проходит жёсткий фильтр
     * движка [WaveEngine.filterAllowed]: дизлайк, поставленный, пока трек ждал в буфере, не должен заиграть.
     */
    private suspend fun fetch(count: Int): List<Track> {
        val result = ArrayList<Track>(count)
        var guard = 0
        while (result.size < count && guard++ < 3) {
            val got = fetchRaw(count - result.size)
            if (got.isEmpty()) break
            result += engine.filterAllowed(got)
        }
        return result
    }

    private suspend fun fetchRaw(count: Int): List<Track> {
        val result = ArrayList<Track>(count)
        while (result.size < count && buffer.isNotEmpty()) result += buffer.removeFirst()
        val remaining = count - result.size
        if (remaining > 0) {
            var more = try {
                engine.next(remaining)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (restarted) throw e
                emptyList()
            }
            if (more.isEmpty() && !restarted) {
                // После перезапуска процесса у движка нет сессии: поднимаем её заново один раз.
                restarted = true
                more = engine.start(seed ?: WaveSeed.MyWave, settings)
            }
            val needed = more.take(remaining)
            result += needed
            buffer.addAll(more.drop(needed.size))
        }
        return result
    }
}
