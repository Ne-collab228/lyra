package com.volna.music.player

import android.content.Context
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Диагностический журнал воспроизведения: события плееров, кроссфейда, маршрута звука и сети — в файл
 * `Android/data/<пакет>/files/diag/playback.log` (читается по adb без run-as). Два файла по ~2 МБ (текущий и .1).
 * До [init] (и в юнит-тестах) пишет только в Logcat.
 */
object DiagLog {
    private const val MAX_BYTES = 2L * 1024 * 1024
    @Volatile private var file: File? = null
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "DiagLog").apply { isDaemon = true } }
    private val fmt = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US) }

    fun init(context: Context) {
        if (file != null) return
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "diag").apply { mkdirs() }
        file = File(dir, "playback.log")
        d("Diag", "=== запуск процесса, журнал включён ===")
    }

    fun d(tag: String, msg: String) { Log.d(tag, msg); write("D", tag, msg) }
    fun w(tag: String, msg: String, t: Throwable? = null) {
        if (t != null) Log.w(tag, msg, t) else Log.w(tag, msg)
        write("W", tag, if (t != null) "$msg [${t.javaClass.simpleName}: ${t.message}]" else msg)
    }

    /** Последние строки журнала в памяти (с временем): контекст для [markDropout] — работает и до [init], и в тестах. */
    private const val RECENT_MAX = 600
    private val recent = ArrayDeque<Pair<Long, String>>()
    @Volatile internal var nowMs: () -> Long = System::currentTimeMillis

    /**
     * Метка «пользователь услышал обрыв»: заметная строка + последние [CONTEXT_MS] мс журнала (в т.ч. «Beat»-пульс),
     * чтобы при разборе не искать момент по времени. Возвращает записанные строки (для тестов).
     */
    fun markDropout(): List<String> {
        val now = nowMs()
        val context = synchronized(recent) { recent.filter { it.first >= now - CONTEXT_MS }.map { it.second } }
        val out = ArrayList<String>()
        out += "=== ПОЛЬЗОВАТЕЛЬ: ПРЕРВАЛОСЬ ==="
        out += "--- контекст за последние ${CONTEXT_MS / 1000} с (${context.size} строк) ---"
        out += context
        out += "--- конец контекста ---"
        out.forEach { w("Mark", it) }
        return out
    }

    private const val CONTEXT_MS = 3_000L

    private fun write(level: String, tag: String, msg: String) {
        val line = "${fmt.get()!!.format(Date())} $level/$tag: $msg\n"
        if (tag != "Mark") synchronized(recent) {
            recent.addLast(nowMs() to line.trimEnd())
            while (recent.size > RECENT_MAX) recent.removeFirst()
        }
        val f = file ?: return
        io.execute {
            runCatching {
                if (f.length() > MAX_BYTES) {
                    val old = File(f.path + ".1")
                    old.delete()
                    f.renameTo(old)
                }
                f.appendText(line)
            }
        }
    }

    /** Подписывает плеер на подробные события. [label] — «main» или «ghost». */
    fun attach(player: ExoPlayer, label: String) = player.addAnalyticsListener(Analytics(label))

    private class Analytics(private val label: String) : AnalyticsListener {
        private val window = Timeline.Window()
        private fun AnalyticsListener.EventTime.at(): String {
            val id = runCatching {
                if (timeline.isEmpty) null else timeline.getWindow(windowIndex, window).mediaItem.mediaId
            }.getOrNull()
            return "[$label ${id ?: "-"} pos=${currentPlaybackPositionMs}мс]"
        }
        private fun log(e: AnalyticsListener.EventTime, msg: String) = d("Player", "${e.at()} $msg")

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) =
            log(eventTime, "состояние=${stateName(state)}")

        override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) =
            log(eventTime, "playWhenReady=$playWhenReady причина=${pwrReason(reason)}")

        override fun onPlaybackSuppressionReasonChanged(eventTime: AnalyticsListener.EventTime, reason: Int) =
            log(eventTime, "подавление воспроизведения=${if (reason == 0) "нет" else if (reason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) "ПОТЕРЯ_ФОКУСА" else "?$reason"}")

        override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) =
            log(eventTime, "isPlaying=$isPlaying")

        override fun onIsLoadingChanged(eventTime: AnalyticsListener.EventTime, isLoading: Boolean) =
            log(eventTime, "загрузка=$isLoading")

        override fun onMediaItemTransition(eventTime: AnalyticsListener.EventTime, mediaItem: MediaItem?, reason: Int) =
            log(eventTime, "смена трека → ${mediaItem?.mediaId} причина=${when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "авто"
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "перемотка/пропуск"
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "повтор"
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> "очередь изменилась"
                else -> "?$reason" }}")

        override fun onPositionDiscontinuity(
            eventTime: AnalyticsListener.EventTime, oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
        ) = log(eventTime, "разрыв позиции ${oldPosition.mediaItemIndex}:${oldPosition.positionMs} → ${newPosition.mediaItemIndex}:${newPosition.positionMs} причина=${when (reason) {
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> "авто-переход"
            Player.DISCONTINUITY_REASON_SEEK -> "seek"
            Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT -> "seek-поправка"
            Player.DISCONTINUITY_REASON_SKIP -> "skip"
            Player.DISCONTINUITY_REASON_REMOVE -> "remove"
            Player.DISCONTINUITY_REASON_INTERNAL -> "internal"
            else -> "?$reason" }}")

        override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
            w("Player", "${eventTime.at()} ОШИБКА ${error.errorCodeName}: ${error.message}", error.cause ?: error)
        }

        override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
            w("Player", "${eventTime.at()} UNDERRUN аудио: буфер=${bufferSizeMs}мс, с последней подачи=${elapsedSinceLastFeedMs}мс")

        override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) =
            w("Player", "${eventTime.at()} ошибка AudioSink", audioSinkError)

        override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) =
            w("Player", "${eventTime.at()} ошибка аудиокодека", audioCodecError)

        override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) =
            log(eventTime, "звук пошёл (onAudioPositionAdvancing), старт вывода=${playoutStartSystemTimeMs}")

        override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) =
            log(eventTime, "AudioTrack создан: ${audioTrackConfig.sampleRate}Гц enc=${audioTrackConfig.encoding} offload=${audioTrackConfig.offload} tunneling=${audioTrackConfig.tunneling} буфер=${audioTrackConfig.bufferSize}")

        override fun onAudioTrackReleased(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) =
            log(eventTime, "AudioTrack освобождён: ${audioTrackConfig.sampleRate}Гц")

        override fun onAudioSessionIdChanged(eventTime: AnalyticsListener.EventTime, audioSessionId: Int) =
            log(eventTime, "audioSessionId=$audioSessionId")

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData,
            error: java.io.IOException, wasCanceled: Boolean,
        ) = w("Player", "${eventTime.at()} ошибка загрузки (отменена=$wasCanceled) ${loadEventInfo.uri.host}", error)

        override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) =
            log(eventTime, "оценка канала=${bitrateEstimate / 1000} кбит/с")
    }

    internal fun stateName(s: Int) = when (s) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "?$s"
    }

    private fun pwrReason(r: Int) = when (r) {
        Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "запрос пользователя/сессии"
        Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "ПОТЕРЯ_АУДИОФОКУСА"
        Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "наушники/BT отключились"
        Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "удалённо"
        Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "конец трека"
        Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> "подавлено слишком долго"
        else -> "?$r"
    }
}
