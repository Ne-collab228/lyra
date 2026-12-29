package com.volna.music.desktop.audio

/**
 * Замок на создание и освобождение нативных колбэков FFmpeg (`object : Read_packet_…`, `Seek_…`).
 *
 * JavaCPP выдаёт им ячейки без синхронизации: два потока могут получить одну и ту же. Тогда один декодер читает байты
 * другого («Invalid data found when processing input»), а после закрытия первого вызов уходит в пустую ячейку и
 * процесс падает с abort в jniavformat.dll. Одновременно открываются два источника звука и клип на фоне.
 */
internal object CallbackSlots
