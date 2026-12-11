package com.volna.music.domain

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PlaybackEventBusImpl @Inject constructor() : PlaybackEventBus {
    private val flow = MutableSharedFlow<PlaybackEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<PlaybackEvent> = flow.asSharedFlow()
    override fun emit(event: PlaybackEvent) { flow.tryEmit(event) }
}
