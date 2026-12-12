package com.volna.music.ui.screens.login

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import com.volna.music.data.auth.SapisidAuth
import com.volna.music.data.auth.parseCookies
import kotlinx.coroutines.launch
import kotlin.coroutines.resume
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

private const val LOGIN_URL =
    "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true" +
        "&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F"
private const val MUSIC_URL = "https://music.youtube.com"

/** JS: visitorData и dataSyncId из ytcfg страницы YouTube Music. */
private const val YTCFG_JS = """(function(){try{var g=function(k){try{return (window.ytcfg&&ytcfg.get&&ytcfg.get(k))||(window.yt&&yt.config_&&yt.config_[k])||''}catch(e){return ''}};return JSON.stringify({v:g('VISITOR_DATA'),d:g('DATASYNC_ID')});}catch(e){return '{}'}})()"""

/** Экран входа в Google/YouTube. Владелец: модуль auth/stream. Сигнатуру не менять — её вызывает навигация. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(onDone: () -> Unit) {
    val vm: LoginViewModel = hiltViewModel()
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("Войдите в аккаунт Google") }
    // WebView не кладём в Compose-состояние: держим ссылку отдельно, а «можно ли назад» — отдельным состоянием.
    val webViewRef = remember { arrayOfNulls<WebView>(1) }
    var canGoBack by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }

    BackHandler(enabled = canGoBack) { webViewRef[0]?.goBack() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(status, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 8.dp))
            TextButton(onClick = onDone) { Text("Отмена") }
        }
        if (progress) LinearProgressIndicator(Modifier.fillMaxWidth())
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    // Google блокирует вход во «встроенных» WebView: убираем маркеры wv из User-Agent
                    settings.userAgentString = settings.userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { progress = true }

                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                            canGoBack = view.canGoBack()
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false

                        override fun onPageFinished(view: WebView, url: String?) {
                            progress = false
                            if (finished || url == null || !url.startsWith(MUSIC_URL)) return
                            val cookies = CookieManager.getInstance().getCookie(MUSIC_URL).orEmpty()
                            if (!SapisidAuth.hasSigningCookie(parseCookies(cookies))) return
                            finished = true
                            status = "Завершаю вход…"
                            view.evaluateJavascript(YTCFG_JS) { raw ->
                                val (vd, ds) = parseYtcfg(raw)
                                scope.launch {
                                    // cookie могли дописаться за время загрузки страницы — читаем заново
                                    val fresh = CookieManager.getInstance().getCookie(MUSIC_URL).orEmpty().ifBlank { cookies }
                                    val r = vm.complete(fresh, vd, ds)
                                    if (r.isSuccess) {
                                        // сессия уже в зашифрованном хранилище — открытые cookie в WebView больше не нужны
                                        clearWebSession()
                                        onDone()
                                    } else {
                                        finished = false
                                        status = "Не удалось войти: ${r.exceptionOrNull()?.message}"
                                    }
                                }
                            }
                        }
                    }
                    loadUrl(LOGIN_URL)
                    webViewRef[0] = this
                }
            },
            onRelease = { webViewRef[0] = null; it.stopLoading(); it.destroy() },
        )
    }
}

/** Стираем cookie и веб-хранилище WebView (иначе вход остаётся там в открытом виде). */
private suspend fun clearWebSession() {
    runCatching {
        val cm = CookieManager.getInstance()
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { c -> cm.removeAllCookies { c.resume(Unit) } }
        cm.flush()
        WebStorage.getInstance().deleteAllData()
    }
}

/** evaluateJavascript возвращает JSON-строку в кавычках: "{\"v\":\"..\"}". */
internal fun parseYtcfg(raw: String?): Pair<String?, String?> {
    if (raw.isNullOrBlank() || raw == "null") return null to null
    return runCatching {
        val inner = (Json.parseToJsonElement(raw) as JsonPrimitive).content
        val o: JsonObject = Json.parseToJsonElement(inner).jsonObject
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        s("v") to s("d")
    }.getOrDefault(null to null)
}
