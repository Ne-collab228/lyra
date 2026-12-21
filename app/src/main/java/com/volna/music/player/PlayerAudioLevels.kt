package com.volna.music.player

import com.volna.music.di.AppScope
import com.volna.music.domain.AudioLevels
import com.volna.music.domain.Bands
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Реальные уровни из PCM основного плеера. Пока на [levels] никто не подписан, процессор только проксирует
 * буферы; при подписке — ~30 Гц анализ окна 1024 сэмпла на Dispatchers.Default.
 */
@Singleton
class PlayerAudioLevels @Inject constructor(
    private val processor: LevelsAudioProcessor,
    @AppScope scope: CoroutineScope,
) : AudioLevels {
    override val levels: StateFlow<Bands> = flow {
        val window = FloatArray(SpectrumAnalyzer.SIZE)
        var analyzer: SpectrumAnalyzer? = null
        var lastWritten = -1L
        processor.enabled = true
        try {
            while (true) {
                delay(FRAME_MS)
                val rate = processor.sampleRate
                val a = analyzer?.takeIf { it.sampleRate == rate } ?: SpectrumAnalyzer(rate).also { analyzer = it }
                val w = processor.written
                // новых сэмплов нет (пауза/между треками) или данных мало -> тишина
                val fresh = w != lastWritten && processor.snapshot(window)
                lastWritten = w
                emit(if (fresh) a.process(window) else a.processSilence())
            }
        } finally {
            processor.enabled = false
        }
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(0, 0), Bands.Silent)

    private companion object { const val FRAME_MS = 33L }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WaveAudioModule {
    @Binds abstract fun levels(impl: PlayerAudioLevels): AudioLevels
}
