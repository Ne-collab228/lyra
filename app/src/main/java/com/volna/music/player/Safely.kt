package com.volna.music.player

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler

/** Хендлер для долгоживущих скоупов: логирует и не даёт непойманному исключению уронить процесс. */
fun logExceptionHandler(tag: String): CoroutineExceptionHandler =
    CoroutineExceptionHandler { _, e -> Log.e(tag, "Необработанное исключение в корутине", e) }

/** Тело коллектора: исключение логируется, подписка живёт дальше; отмена пробрасывается. */
inline fun safely(tag: String, block: () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.e(tag, "Ошибка в обработчике", e)
    }
}

/** Suspend-вариант [safely]. */
suspend inline fun safelySuspend(tag: String, crossinline block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.e(tag, "Ошибка в обработчике", e)
    }
}
