// ПОДМЕНА android.content.Intent: хватает для «Поделиться» (в буфер обмена) и открытия ссылок (в браузере).
package android.content

import android.net.Uri

class ContentResolver

class Intent(var action: String? = null) {
    var type: String? = null
    var dataString: String? = null
    private val extras = HashMap<String, Any?>()
    private var inner: Intent? = null

    fun putExtra(name: String, value: String?): Intent = apply { extras[name] = value }
    fun getStringExtra(name: String): String? = extras[name] as? String
    fun addFlags(flags: Int): Intent = this
    fun setData(uri: Uri?): Intent = apply { dataString = uri?.toString() }
    internal fun target(): Intent = inner ?: this

    companion object {
        const val ACTION_SEND = "android.intent.action.SEND"
        const val ACTION_VIEW = "android.intent.action.VIEW"
        const val EXTRA_TEXT = "android.intent.extra.TEXT"
        const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
        @JvmStatic fun createChooser(target: Intent, title: CharSequence?): Intent = Intent(target.action).also { it.inner = target }
    }
}
