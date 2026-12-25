package com.volna.music.desktop.player

import com.volna.music.desktop.audio.AudioEngine
import com.volna.music.domain.AudioLevels
import com.volna.music.domain.Bands
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Уровни для экрана «Волна»: берутся из аудио-движка (считаются им, только пока кто-то подписан). */
class EngineAudioLevels(engine: AudioEngine, scope: CoroutineScope) : AudioLevels {
    override val levels: StateFlow<Bands> =
        engine.levels.map { Bands(it.bass, it.mid, it.treble) }
            .stateIn(scope, SharingStarted.WhileSubscribed(0, 0), Bands.Silent)
}
