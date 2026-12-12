package com.volna.music.util

import kotlin.coroutines.cancellation.CancellationException

/** Как [runCatching], но [CancellationException] пробрасывается (иначе отменённая корутина «проглатывает» отмену). */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
