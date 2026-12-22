package com.volna.music.desktop.audio

/** Создаёт движок с выводом через javax.sound.sampled. Вызывать [AudioEngine.close] при выходе. */
fun createAudioEngine(log: (String) -> Unit): AudioEngine = DefaultAudioEngine(log, JavaSoundSinkFactory(log))
