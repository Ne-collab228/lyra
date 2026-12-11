package com.volna.music.data.stream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Работа с JS-плеером YouTube (base.js): signatureTimestamp для /player и расшифровка signatureCipher / параметра `n`.
 * Реализация переиспользует Rhino-деобфускатор NewPipeExtractor.
 */
interface JsPlayer {
    suspend fun signatureTimestamp(videoId: String): Int?

    /** Прямой URL формата: расшифрованный signatureCipher и/или параметр `n`. null — не удалось. */
    suspend fun materialize(videoId: String, f: PlayerFormat): String?
}

object NoJsPlayer : JsPlayer {
    override suspend fun signatureTimestamp(videoId: String): Int? = null
    override suspend fun materialize(videoId: String, f: PlayerFormat): String? = f.url?.takeIf { !CipherUtil.hasN(it) }
}

/** Чистые функции разбора шифра (тестируются без сети). */
object CipherUtil {
    class Parsed(val s: String, val sp: String, val url: String)

    fun parse(cipher: String): Parsed? {
        val m = cipher.split('&').mapNotNull { p ->
            val i = p.indexOf('=')
            if (i <= 0) null else p.substring(0, i) to URLDecoder.decode(p.substring(i + 1), "UTF-8")
        }.toMap()
        val s = m["s"] ?: return null
        val url = m["url"] ?: return null
        return Parsed(s, m["sp"] ?: "signature", url)
    }

    fun withSignature(p: Parsed, signature: String): String =
        p.url + (if (p.url.contains('?')) "&" else "?") + p.sp + "=" + URLEncoder.encode(signature, "UTF-8")

    private val N = Regex("[?&]n=")
    fun hasN(url: String) = N.containsMatchIn(url)
}

class NewPipeJsPlayer(private val http: OkHttpClient) : JsPlayer {
    override suspend fun signatureTimestamp(videoId: String): Int? = withContext(Dispatchers.IO) {
        try {
            NewPipeRuntime.ensure(http)
            YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
    }

    override suspend fun materialize(videoId: String, f: PlayerFormat): String? = withContext(Dispatchers.IO) {
        try {
            NewPipeRuntime.ensure(http)
            var url = f.url
            if (url == null) {
                val p = CipherUtil.parse(f.cipher ?: return@withContext null) ?: return@withContext null
                url = CipherUtil.withSignature(p, YoutubeJavaScriptPlayerManager.deobfuscateSignature(videoId, p.s))
            }
            if (CipherUtil.hasN(url)) url = YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(videoId, url)
            url
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
    }
}
