package com.volna.music.desktop.audio

/** Создаёт движок с выводом через javax.sound.sampled. Вызывать [AudioEngine.close] при выходе. */
fun createAudioEngine(log: (String) -> Unit): AudioEngine =
    // -Dlyra.audio=null: беззвучный вывод в реальном времени (стенды без звуковой карты, замеры, прогоны)
    DefaultAudioEngine(log, if (System.getProperty("lyra.audio") == "null") NullSinkFactory(log) else JavaSoundSinkFactory(log))
