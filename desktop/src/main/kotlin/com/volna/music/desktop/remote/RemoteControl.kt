package com.volna.music.desktop.remote

import com.volna.music.desktop.player.DesktopPlayerController
import com.volna.music.desktop.player.QueueEdit
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.NotLoggedInException
import com.volna.music.domain.QueueSource
import com.volna.music.domain.RepeatMode
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveActivity
import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveLanguage
import com.volna.music.domain.WaveMood
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Page
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.Lyrics
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** То, чем пользуется приложение само: команды мода идут теми же путями. */
internal class RemoteDeps(
    val player: DesktopPlayerController,
    val music: MusicRepository,
    val settings: SettingsRepository,
    val auth: AuthRepository,
    val network: NetworkMonitor,
    val likes: StateFlow<Map<String, LikeStatus>>,
    /** Оценка так, как её ставит интерфейс (UiCoordinator.rate). */
    val rate: (Track, LikeStatus) -> Unit,
    /** Вывести окно вперёд; false — окна ещё нет. */
    val show: () -> Boolean,
    val appVersion: String,
    val log: (String) -> Unit,
    val images: suspend (String, Int) -> Pixels? = ::loadFromImageCache,
)

/** Команды протокола и связь с событиями. Живёт, пока включено «Управление из Minecraft». */
internal class RemoteControl(
    private val deps: RemoteDeps,
    private val limits: RemoteLimits = RemoteLimits(),
    timing: EventTiming = EventTiming(),
) : RemoteHandler, AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val player = deps.player
    private val covers = RemoteCovers(deps.images)
    private val views = RemoteViews(covers, TrackBook())
    private val events = RemoteEvents(
        views, covers, player.state, player.volume, ::canLike, deps.likes, { deps.settings.settings.value.wave },
        listOf<Flow<*>>(deps.auth.state, deps.settings.settings), scope, timing,
    )
    /** Громкость до «выключить звук», как у кнопки в панели плеера. */
    @Volatile private var audible = player.volume.value.takeIf { it > 0f } ?: 0.8f

    init { scope.launch { player.volume.collect { if (it > 0f) audible = it } } }

    private fun canLike() = deps.auth.state.value is AuthState.LoggedIn

    override fun greeting(): String = buildJsonObject {
        put("hello", PROTOCOL_VERSION)
        put("app", deps.appVersion)
        putJsonArray("features") { listOf("search", "library", "lyrics", "wave", "volume", "like").forEach { add(it) } }
    }.toString()

    override fun connected(link: RemoteLink): RemoteSession = Session(link).also { events.add(link) }

    override fun close() { scope.cancel() }

    private class Entry(val kind: String, val ref: String, val title: String, val track: Track?, val section: Int)
    private class Listing(val entries: List<Entry>, val source: QueueSource)

    private inner class Session(private val link: RemoteLink) : RemoteSession {
        private val job = SupervisorJob(scope.coroutineContext[kotlinx.coroutines.Job])
        // Свои потоки, не из общего запаса Dispatchers.IO: отправка ответа клиенту, переставшему читать, ждёт до
        // RemoteLimits.writeStallMs, и эти ожидания не должны занимать потоки, нужные плееру
        private val tasks = CoroutineScope(scope.coroutineContext + job + Dispatchers.IO.limitedParallelism(SLOW_THREADS))
        private val running = AtomicInteger()
        private val lists = LinkedHashMap<Long, Listing>()
        private var listNumber = 0L
        /** (вид, ref), выданные этому клиенту: открыть можно только их. */
        private val issued = Lru<String, String>(5_000)

        override fun onMessage(message: JsonObject?) {
            if (message == null) { link.reply(errorReply(null, "bad_request", "Это не JSON")); return }
            val id = (message["id"] as? JsonPrimitive)?.takeIf { !it.isString || it.content.length <= 64 }
            val command = message.string("do")
            if (command == null) {
                if (id != null) link.reply(errorReply(id, "bad_request", "Неверная команда"))
                return
            }
            if (command !in SLOW) {
                // быстрые команды выполняются по порядку прямо в потоке чтения
                link.reply(runBlocking { answer(id, command, message, QUICK_TIMEOUT_MS) })
                return
            }
            if (running.incrementAndGet() > limits.inFlight) {
                running.decrementAndGet()
                link.reply(errorReply(id, "busy", "Lyra ещё выполняет прежние запросы"))
                return
            }
            tasks.launch {
                // место освобождается только после отправки: пока клиент не читает, новые запросы получают busy
                try { link.reply(answer(id, command, message, SLOW_TIMEOUT_MS)) } finally { running.decrementAndGet() }
            }
        }

        override fun close() {
            events.remove(link)
            job.cancel()
        }

        private suspend fun answer(id: JsonElement?, command: String, message: JsonObject, timeoutMs: Long): String = try {
            val reply = okReply(id, withTimeout(timeoutMs) { run(command, message) })
            if (reply.toByteArray().size >= MAX_SERVER_LINE) errorReply(id, "failed", "Слишком большой ответ") else reply
        } catch (e: RemoteError) {
            errorReply(id, e.code, e.text)
        } catch (_: NotLoggedInException) {
            errorReply(id, "login", "Войдите в аккаунт в Lyra")
        } catch (_: TimeoutCancellationException) {
            failure(id, command, "TimeoutCancellationException", offline = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(id, command, e.javaClass.simpleName, offline = e is IOException)
        }

        private fun failure(id: JsonElement?, command: String, what: String, offline: Boolean): String {
            // ни текста исключения, ни полей команды: там могут быть запрос поиска и адреса
            deps.log("Управление из Minecraft: команда ${command.takeIf { it in SLOW } ?: "управления"} не удалась ($what)")
            return if (offline || !deps.network.isOnline.value) errorReply(id, "offline", "Нет связи с YouTube Music")
            else errorReply(id, "failed", "Lyra не смогла выполнить команду")
        }

        private suspend fun run(command: String, m: JsonObject): JsonObject? {
            when (command) {
                "toggle" -> { requireQueue(); player.togglePlayPause() }
                "play" -> { requireQueue(); player.play() }
                "pause" -> player.pause()
                "next" -> { requireQueue(); player.next() }
                "previous" -> { requireQueue(); player.previous() }
                "seek" -> {
                    val position = m.long("positionMs") ?: badRequest()
                    requireQueue()
                    // как полоса перемотки в Lyra: не дальше конца трека
                    val end = player.state.value.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
                    player.seekTo(position.coerceIn(0, end))
                }
                "volume" -> player.setVolume((m.number("value") ?: badRequest()).coerceIn(0.0, 1.0).toFloat())
                "mute" -> {
                    val mute = m.boolean("value") ?: badRequest()
                    val now = player.volume.value
                    if (mute && now > 0f) { audible = now; player.setVolume(0f) }
                    else if (!mute && now <= 0f) player.setVolume(audible)
                }
                "repeat" -> player.setRepeat(enumOf<RepeatMode>(m.string("value")) ?: badRequest())
                "shuffle" -> {
                    val value = m.boolean("value") ?: badRequest()
                    if (!canShuffle(player.state.value)) throw RemoteError("failed", "В «Волне» порядок выбирает Lyra")
                    player.setShuffle(value)
                }
                "like" -> like(m)
                "queue.skip", "queue.remove", "queue.move", "queue.next", "queue.add" -> queue(command, m)
                "wave" -> wave(m)
                "search" -> return search(m)
                "library" -> return library()
                "open" -> return open(m)
                "playFrom" -> playFrom(m)
                "lyrics" -> return lyrics(m)
                "cover" -> {
                    val key = m.string("key") ?: badRequest()
                    val size = (m.int("size") ?: badRequest()).coerceIn(64, 512)
                    val png = try {
                        covers.png(key, size) ?: notFound("Такой обложки нет")
                    } catch (e: RemoteError) {
                        if (e.code != "failed" || deps.network.isOnline.value) throw e
                        throw RemoteError("offline", "Нет связи с YouTube Music")
                    }
                    return buildJsonObject { put("png", png) }
                }
                "show" -> if (!deps.show()) throw RemoteError("failed", "Окно Lyra ещё не готово")
                else -> throw RemoteError("unknown", "Lyra не знает такой команды")
            }
            player.settle()
            return null
        }

        private fun requireQueue() {
            if (player.state.value.queue.isEmpty()) notFound("Очередь пуста")
        }

        /** Трек по id из очереди или из того, что Lyra уже показывала клиенту. */
        private fun track(id: String): Track = views.book.find(id, player.state.value.queue) ?: notFound("Трек не найден")

        /** Трек из поля `track`, без поля — текущий. */
        private fun trackOrCurrent(m: JsonObject): Track {
            if (m["track"] == null) return player.state.value.current ?: notFound("Ничего не играет")
            return track(m.string("track") ?: badRequest())
        }

        private fun like(m: JsonObject) {
            val value = enumOf<LikeStatus>(m.string("value")) ?: badRequest()
            val t = trackOrCurrent(m)
            if (!canLike()) needLogin()
            deps.rate(t, value)
        }

        private suspend fun queue(command: String, m: JsonObject) {
            if (command == "queue.next" || command == "queue.add") {
                val t = track(m.string("track") ?: badRequest())
                if (command == "queue.next") player.playNext(t) else player.addToQueue(listOf(t))
                return
            }
            val index = m.int(if (command == "queue.move") "from" else "index") ?: badRequest()
            val edit = when (command) {
                "queue.skip" -> QueueEdit.Skip
                "queue.remove" -> QueueEdit.Remove
                else -> QueueEdit.Move(m.int("to") ?: badRequest())
            }
            if (!player.editQueue(index, m.string("track"), edit)) notFound("Очередь уже изменилась")
        }

        private suspend fun wave(m: JsonObject) {
            val seed = if (m["track"] == null) WaveSeed.MyWave else WaveSeed.ByTrack(track(m.string("track") ?: badRequest()))
            val named = listOf("activity", "mood", "character", "language").any { it in m }
            if (!named) { player.playWave(seed, null); return }
            deps.settings.loaded.let { loaded -> if (!loaded.value) throw RemoteError("busy", "Lyra ещё загружается") }
            // как в приложении: выбранное сохраняется, не названное остаётся прежним; null или "" — сбросить
            val old = deps.settings.settings.value.wave
            val next = old.copy(
                activity = chosen<WaveActivity>(m, "activity", old.activity),
                mood = chosen<WaveMood>(m, "mood", old.mood),
                character = chosen<WaveCharacter>(m, "character", old.character) ?: WaveCharacter.DEFAULT,
                language = chosen<WaveLanguage>(m, "language", old.language),
            )
            deps.settings.update { it.copy(wave = next) }
            player.playWave(seed, next)
        }

        private inline fun <reified T : Enum<T>> chosen(m: JsonObject, name: String, old: T?): T? {
            val field = m[name] ?: return old
            if (field is kotlinx.serialization.json.JsonNull || m.string(name) == "") return null
            return enumOf<T>(m.string(name)) ?: badRequest()
        }

        private suspend fun search(m: JsonObject): JsonObject {
            val query = m.string("query")?.trim()?.takeIf { it.isNotEmpty() && it.length <= 500 } ?: badRequest()
            val filter = if (m["filter"] == null) SearchFilter.ALL else enumOf<SearchFilter>(m.string("filter")) ?: badRequest()
            val results = deps.music.search(query, filter)
            val entries = results.sections.flatMapIndexed { i, section -> section.items.map { entry(it, i) } }
            return listing(entries, QueueSource.Search)
        }

        private suspend fun library(): JsonObject {
            if (!canLike()) needLogin()
            val liked = Entry("LIKED", "liked", "Мне нравится", null, 0)
            val playlists = deps.music.libraryPlaylists().map { entry(BrowseItem.PlaylistItem(it), 0) }
            return listing(listOf(Listed(liked)) + playlists, QueueSource.Other)
        }

        private suspend fun open(m: JsonObject): JsonObject {
            val kind = m.string("kind") ?: badRequest()
            val ref = m.string("ref") ?: badRequest()
            if (kind == "TRACK") badRequest()
            val known = issued["$kind\n$ref"] ?: notFound()
            var title = known
            val source: QueueSource
            val entries: List<Listed> = when (kind) {
                "ALBUM" -> {
                    val album = deps.music.withSongs(deps.music.album(ref))
                    title = album.title
                    source = QueueSource.Album(ref)
                    album.tracks.map { entry(BrowseItem.TrackItem(it), 0, album.thumbnailUrl) }
                }
                "PLAYLIST" -> {
                    source = QueueSource.Playlist(ref)
                    var continuation: String? = null
                    val tracks = ArrayList<Track>()
                    do {
                        val page = deps.music.playlist(ref, continuation)
                        if (continuation == null) title = page.title
                        tracks += page.tracks
                        continuation = page.continuation
                    } while (continuation != null && tracks.size < LIST_LIMIT && page.tracks.isNotEmpty())
                    tracks.map { entry(BrowseItem.TrackItem(it), 0) }
                }
                "LIKED" -> {
                    if (!canLike()) needLogin()
                    source = QueueSource.Liked
                    allPages { deps.music.likedSongs(it) }.map { entry(BrowseItem.TrackItem(it), 0) }
                }
                "ARTIST" -> {
                    val artist = deps.music.artist(ref)
                    title = artist.name
                    source = QueueSource.Other
                    artist.sections.flatMapIndexed { i, section -> section.items.map { entry(it, i) } }
                }
                else -> badRequest()
            }
            val body = listing(entries, source)
            return JsonObject(body + ("title" to JsonPrimitive(title.clip())))
        }

        private suspend fun allPages(load: suspend (String?) -> Page<Track>): List<Track> {
            val out = ArrayList<Track>()
            var continuation: String? = null
            do {
                val page = load(continuation)
                out += page.items
                continuation = page.continuation
            } while (continuation != null && out.size < LIST_LIMIT && page.items.isNotEmpty())
            return out
        }

        private fun entry(item: BrowseItem, section: Int, cover: String? = null): Listed = when (item) {
            is BrowseItem.TrackItem -> item.track.let { Listed(Entry("TRACK", it.videoId, it.title, it, section), it.artistsText, it.thumbnailUrl ?: cover) }
            is BrowseItem.AlbumItem -> item.album.let {
                Listed(Entry("ALBUM", it.id, it.title, null, section), listOfNotNull(it.type, it.artists.joinToString(", ") { a -> a.name }.ifEmpty { null }, it.year).joinToString(" · "), it.thumbnailUrl)
            }
            is BrowseItem.ArtistItem -> item.artist.let { Listed(Entry("ARTIST", it.id, it.name, null, section), it.subtitle.orEmpty(), it.thumbnailUrl) }
            is BrowseItem.PlaylistItem -> item.playlist.let { Listed(Entry("PLAYLIST", it.id, it.title, null, section), it.subtitle.orEmpty(), it.thumbnailUrl) }
        }

        /** Запомнить список (последние [LISTS] у клиента) и описать его. */
        private fun listing(all: List<Listed>, source: QueueSource): JsonObject {
            val shown = all.take(LIST_LIMIT)
            val number = synchronized(lists) {
                val n = ++listNumber
                lists[n] = Listing(shown.map { it.entry }, source)
                while (lists.size > LISTS) lists.remove(lists.keys.first())
                n
            }
            val known = deps.likes.value
            return buildJsonObject {
                put("list", number)
                putJsonArray("items") {
                    shown.forEach { item ->
                        val e = item.entry
                        issued["${e.kind}\n${e.ref}"] = e.title
                        addJsonObject {
                            put("kind", e.kind)
                            put("ref", e.ref)
                            put("title", e.title.clip())
                            put("subtitle", item.subtitle.clip())
                            put("cover", covers.key(item.cover, e.title))
                            if (e.track != null) put("track", views.track(e.track, known, item.cover))
                        }
                    }
                }
            }
        }

        private fun playFrom(m: JsonObject) {
            val number = m.long("list") ?: badRequest()
            val index = m.int("index") ?: badRequest()
            val listing = synchronized(lists) { lists[number] } ?: notFound("Этот список уже забыт, откройте его снова")
            val chosen = listing.entries.getOrNull(index) ?: notFound()
            if (chosen.track == null) badRequest()
            // как в приложении: в очередь идут треки той же полки
            val shelf = listing.entries.filter { it.section == chosen.section && it.track != null }
            player.playQueue(shelf.map { it.track!! }, shelf.indexOf(chosen), listing.source)
        }

        private suspend fun lyrics(m: JsonObject): JsonObject {
            val t = trackOrCurrent(m)
            val lyrics = lyricsOf(t)?.takeIf { it.text.isNotBlank() } ?: notFound("Для этого трека нет текста")
            val synced = lyrics.synced
            return buildJsonObject {
                if (!synced.isNullOrEmpty()) putJsonArray("synced") {
                    synced.take(2_000).forEach { line -> addJsonObject { put("ms", line.startMs); put("text", line.text.clip()) } }
                } else put("text", lyrics.text.clip(100_000))
            }
        }

        /** Ответ по протоколу один, поэтому берётся последний вариант: с таймингами, если они нашлись. */
        private suspend fun lyricsOf(t: Track): Lyrics? {
            val state = player.state.value
            // тайминги сверяются с длительностью того, что реально играет
            val asked = if (t.videoId == state.current?.videoId && state.durationMs > 0) t.copy(durationMs = state.durationMs) else t
            var found: Lyrics? = null
            try {
                deps.music.lyrics(asked).collect { found = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // обычный текст уже есть, не нашлись только тайминги
                if (found == null) throw e
            }
            return found
        }
    }

    private class Listed(val entry: Entry, val subtitle: String = "", val cover: String? = null)

    private inline fun <reified T : Enum<T>> enumOf(name: String?): T? = enumValues<T>().firstOrNull { it.name == name }

    private companion object {
        const val QUICK_TIMEOUT_MS = 5_000L
        const val SLOW_TIMEOUT_MS = 25_000L
        const val SLOW_THREADS = 2
        const val LISTS = 20
        const val LIST_LIMIT = 500
        val SLOW = setOf("search", "library", "open", "lyrics", "cover")
    }
}
