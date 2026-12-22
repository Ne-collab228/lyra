// ПОДМЕНА: на desktop своего WebView нет (вход идёт через отдельный профиль браузера), общий код только «чистит» куки.
package android.webkit

class CookieManager private constructor() {
    fun removeAllCookies(callback: ((Boolean) -> Unit)?) { callback?.invoke(true) }
    fun flush() {}
    companion object {
        private val instance = CookieManager()
        @JvmStatic fun getInstance(): CookieManager = instance
    }
}

class WebStorage private constructor() {
    fun deleteAllData() {}
    companion object {
        private val instance = WebStorage()
        @JvmStatic fun getInstance(): WebStorage = instance
    }
}
