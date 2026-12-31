package com.volna.music.desktop.player

import com.volna.music.domain.RepeatMode
import com.volna.music.domain.model.Track
import kotlin.random.Random

/**
 * Очередь воспроизведения без звука и потоков: список, текущий трек, перемешивание, повтор.
 * Отдельный класс, чтобы логику переходов можно было проверить тестами.
 *
 * Порядок показа ([tracks]) всегда исходный; перемешанный порядок воспроизведения хранится отдельно
 * (текущий трек в нём всегда первый среди ещё не сыгранных).
 */
class PlayQueue(private val random: Random = Random.Default) {
    private class Entry(var track: Track)

    /** Список с доступом к счётчику структурных изменений: копия для показа строится только после них. */
    private class Items : ArrayList<Entry>() { val mods: Int get() = modCount }
    private val items = Items()
    private var cachedTracks: List<Track> = emptyList()
    private var cachedMods = -1
    private var playOrder = ArrayList<Entry>()
    private var currentEntry: Entry? = null

    var shuffle: Boolean = false
        private set
    var repeat: RepeatMode = RepeatMode.OFF

    val tracks: List<Track> get() {
        if (cachedMods != items.mods) { cachedTracks = items.map { it.track }; cachedMods = items.mods }
        return cachedTracks
    }
    val size: Int get() = items.size
    val isEmpty: Boolean get() = items.isEmpty()
    val current: Track? get() = currentEntry?.track
    val currentIndex: Int get() = currentEntry?.let { items.indexOf(it) } ?: -1

    /** Уточнить данные треков [videoId] на месте (нашёлся артист). true — что-то изменилось. */
    fun update(videoId: String, change: (Track) -> Track): Boolean {
        var changed = false
        for (e in items) {
            if (e.track.videoId != videoId) continue
            val t = change(e.track)
            if (t != e.track) { e.track = t; changed = true }
        }
        if (changed) cachedMods = -1
        return changed
    }

    fun replace(newTracks: List<Track>, startIndex: Int) {
        items.clear()
        newTracks.forEach { items.add(Entry(it)) }
        currentEntry = items.getOrNull(startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
        rebuildOrder()
    }

    fun clear() { items.clear(); playOrder.clear(); currentEntry = null }

    /** Поправить данные трека во всех его вхождениях (настоящая длина, песня вместо клипа), не трогая порядок. */
    fun update(videoId: String, transform: (Track) -> Track) {
        for (e in items) if (e.track.videoId == videoId) { e.track = transform(e.track); cachedMods = -1 }
    }

    private fun rebuildOrder() {
        val cur = currentEntry
        playOrder = if (!shuffle || cur == null) ArrayList(items) else {
            val rest = items.filter { it !== cur }.shuffled(random)
            ArrayList<Entry>(items.size).apply { add(cur); addAll(rest) }
        }
    }

    fun setShuffleEnabled(enabled: Boolean) {
        if (shuffle == enabled) return
        shuffle = enabled
        rebuildOrder()
    }

    /** Следующий трек: при автопереходе [auto] и повторе одного трека — он же. null — очередь закончилась. */
    fun peekNext(auto: Boolean): Track? = nextEntry(auto)?.track
    fun nextIndex(auto: Boolean): Int? = nextEntry(auto)?.let { items.indexOf(it) }

    private fun nextEntry(auto: Boolean): Entry? {
        val cur = currentEntry ?: return null
        if (auto && repeat == RepeatMode.ONE) return cur
        val pos = playOrder.indexOf(cur)
        playOrder.getOrNull(pos + 1)?.let { return it }
        return if (repeat == RepeatMode.ALL) playOrder.firstOrNull() else null
    }

    private fun previousEntry(): Entry? {
        val cur = currentEntry ?: return null
        val pos = playOrder.indexOf(cur)
        playOrder.getOrNull(pos - 1)?.let { return it }
        return if (repeat == RepeatMode.ALL) playOrder.lastOrNull() else null
    }

    fun peekPrevious(): Track? = previousEntry()?.track

    /** Перейти на следующий; false — дальше нет. */
    fun advance(auto: Boolean): Boolean { currentEntry = nextEntry(auto) ?: return false; return true }
    fun stepBack(): Boolean { currentEntry = previousEntry() ?: return false; return true }

    /** Перейти на трек с индексом [index] (в исходном порядке); порядок воспроизведения продолжается с его места. */
    fun moveTo(index: Int): Boolean {
        currentEntry = items.getOrNull(index) ?: return false
        return true
    }

    /** Вставить трек сразу после текущего (в обоих порядках). */
    fun insertNext(track: Track) {
        val e = Entry(track)
        val cur = currentEntry
        items.add(if (cur == null) items.size else items.indexOf(cur) + 1, e)
        playOrder.add(if (cur == null) playOrder.size else playOrder.indexOf(cur) + 1, e)
        if (cur == null) currentEntry = e
    }

    fun append(more: List<Track>) {
        for (t in more) {
            val e = Entry(t)
            items.add(e)
            if (shuffle && currentEntry != null) {
                val from = playOrder.indexOf(currentEntry) + 1
                playOrder.add(random.nextInt(from, playOrder.size + 1), e)
            } else playOrder.add(e)
        }
        if (currentEntry == null) { currentEntry = items.firstOrNull(); rebuildOrder() }
    }

    /** @return true, если удалён текущий трек (текущим становится следующий в порядке воспроизведения, если он есть). */
    fun remove(index: Int): Boolean {
        val e = items.getOrNull(index) ?: return false
        val wasCurrent = e === currentEntry
        if (wasCurrent) {
            val pos = playOrder.indexOf(e)
            currentEntry = playOrder.getOrNull(pos + 1) ?: playOrder.getOrNull(pos - 1)
        }
        items.removeAt(index)
        playOrder.remove(e)
        return wasCurrent
    }

    fun move(from: Int, to: Int) {
        if (from !in items.indices || to !in items.indices || from == to) return
        val e = items.removeAt(from)
        items.add(to, e)
        if (!shuffle) playOrder = ArrayList(items)
    }

    /** Сколько треков после текущего в порядке воспроизведения. */
    fun ahead(): Int = currentEntry?.let { (playOrder.size - 1 - playOrder.indexOf(it)).coerceAtLeast(0) } ?: 0

    /** Убрать из истории (треки перед текущим), оставив [keep] последних. Для бесконечной очереди волны. */
    fun trimHistory(keep: Int): Int {
        val pos = currentEntry?.let { playOrder.indexOf(it) } ?: return 0
        val drop = pos - keep
        if (drop <= 0) return 0
        val gone = playOrder.subList(0, drop).toList()
        playOrder.removeAll(gone.toSet())
        items.removeAll(gone.toSet())
        return drop
    }

    /** Ближайшие [n] треков после текущего в порядке воспроизведения (без учёта повтора одного трека). */
    fun upcoming(n: Int): List<Track> {
        val pos = currentEntry?.let { playOrder.indexOf(it) } ?: return emptyList()
        return playOrder.drop(pos + 1).take(n).map { it.track }
    }

    /** Индексы (в исходном порядке показа) всех вхождений трека. */
    fun indicesOf(videoId: String): List<Int> = items.indices.filter { items[it].track.videoId == videoId }

    /** Убрать из ещё не сыгранной части треки по условию (дизлайк в волне). */
    fun dropUpcoming(predicate: (Track) -> Boolean) {
        val cur = currentEntry
        val pos = cur?.let { playOrder.indexOf(it) } ?: -1
        val gone = playOrder.drop(pos + 1).filter { predicate(it.track) && it !== cur }
        playOrder.removeAll(gone.toSet())
        items.removeAll(gone.toSet())
    }
}
