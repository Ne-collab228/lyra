package com.volna.music.ui.screens.wave

import com.volna.music.di.AppScope
import com.volna.music.domain.AudioLevels
import com.volna.music.domain.Bands
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** Синтетический сигнал: бочка 120 BPM (на каждую долю), хэт на восьмых, середина — медленная «мелодия». */
fun syntheticBands(timeSec: Float, bpm: Float = 120f): Bands {
    val beat = 60f / bpm
    val inBeat = (timeSec % beat) / beat // 0..1 внутри доли
    val kick = exp(-inBeat * 7f)
    val half = ((timeSec + beat / 2f) % beat) / beat
    val hat = exp(-half * 14f) * (0.55f + 0.45f * sin(timeSec * 2.1f).let { abs(it) })
    val mid = 0.35f + 0.25f * sin(timeSec * 2f * PI.toFloat() / (beat * 4f)) + 0.15f * kick
    return Bands(kick.coerceIn(0f, 1f), mid.coerceIn(0f, 1f), hat.pow(1.0f).coerceIn(0f, 1f))
}

/** Тестовая реализация [AudioLevels]: считает синтетический бит только пока на поток кто-то подписан (~30 Гц). */
@Singleton
class FakeAudioLevels @Inject constructor(@AppScope scope: CoroutineScope) : AudioLevels {
    override val levels: StateFlow<Bands> = flow {
        val t0 = System.nanoTime()
        while (true) {
            emit(syntheticBands((System.nanoTime() - t0) / 1e9f))
            delay(33)
        }
    }.stateIn(scope, SharingStarted.WhileSubscribed(0, 0), Bands.Silent)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WaveAudioModule {
    /** Шаг 2: заменить на реализацию с реальным FFT. */
    @Binds abstract fun levels(impl: FakeAudioLevels): AudioLevels
}
