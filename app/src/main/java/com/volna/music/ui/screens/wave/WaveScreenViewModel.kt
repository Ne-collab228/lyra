package com.volna.music.ui.screens.wave

import androidx.lifecycle.ViewModel
import com.volna.music.domain.AudioLevels
import com.volna.music.domain.Bands
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Уровни звука для экрана «Волна». Остальное состояние берётся из PlayerViewModel и WaveViewModel. */
@HiltViewModel
class WaveScreenViewModel @Inject constructor(audio: AudioLevels) : ViewModel() {
    val levels: StateFlow<Bands> = audio.levels
}
