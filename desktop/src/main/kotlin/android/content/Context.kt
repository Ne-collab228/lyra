// ПОДМЕНА android.content.Context / SharedPreferences для desktop: ровно то, что нужно общему коду (файлы и мелкие настройки).
package android.content

import java.io.File
import java.util.Properties

interface SharedPreferences {
    val all: Map<String, *>
    fun getString(key: String, defValue: String?): String?
    fun getLong(key: String, defValue: Long): Long
    fun getInt(key: String, defValue: Int): Int
    fun getBoolean(key: String, defValue: Boolean): Boolean
    fun contains(key: String): Boolean
    fun edit(): Editor

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putLong(key: String, value: Long): Editor
        fun putInt(key: String, value: Int): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun apply()
        fun commit(): Boolean
    }
}

/** Настройки в одном файле .properties; значения хранятся строками с типом в имени-префиксе. */
internal class FilePrefs(private val file: File) : SharedPreferences {
    private val data = LinkedHashMap<String, Any>()

    init {
        if (file.exists()) try {
            val p = Properties().also { pr -> file.inputStream().use { pr.load(it.reader(Charsets.UTF_8)) } }
            for (k in p.stringPropertyNames()) {
                val v = p.getProperty(k)
                when (v.firstOrNull()) {
                    's' -> data[k] = v.substring(1)
                    'l' -> v.substring(1).toLongOrNull()?.let { data[k] = it }
                    'i' -> v.substring(1).toIntOrNull()?.let { data[k] = it }
                    'b' -> data[k] = v.substring(1) == "1"
                }
            }
        } catch (e: Exception) {
            // повреждённый файл откладывается в сторону, запуск идёт с настройками по умолчанию
            data.clear()
            com.volna.music.desktop.data.SafeFiles.quarantine(file, { m -> System.err.println(m) }, e)
        }
    }

    @Synchronized private fun flush() {
        val p = Properties()
        for ((k, v) in data) p.setProperty(k, when (v) { is String -> "s$v"; is Long -> "l$v"; is Int -> "i$v"; is Boolean -> "b${if (v) 1 else 0}"; else -> continue })
        val out = java.io.ByteArrayOutputStream()
        out.writer(Charsets.UTF_8).use { p.store(it, null) }
        com.volna.music.desktop.data.SafeFiles.writeAtomic(file, out.toByteArray())
    }

    @get:Synchronized override val all: Map<String, *> get() = LinkedHashMap(data)
    @Synchronized override fun getString(key: String, defValue: String?) = data[key] as? String ?: defValue
    @Synchronized override fun getLong(key: String, defValue: Long) = data[key] as? Long ?: defValue
    @Synchronized override fun getInt(key: String, defValue: Int) = data[key] as? Int ?: defValue
    @Synchronized override fun getBoolean(key: String, defValue: Boolean) = data[key] as? Boolean ?: defValue
    @Synchronized override fun contains(key: String) = key in data

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val ops = ArrayList<() -> Unit>()
        override fun putString(key: String, value: String?) = apply { ops += { if (value == null) data.remove(key) else data[key] = value } }
        override fun putLong(key: String, value: Long) = apply { ops += { data[key] = value } }
        override fun putInt(key: String, value: Int) = apply { ops += { data[key] = value } }
        override fun putBoolean(key: String, value: Boolean) = apply { ops += { data[key] = value } }
        override fun remove(key: String) = apply { ops += { data.remove(key) } }
        override fun clear() = apply { ops += { data.clear() } }
        override fun apply() { synchronized(this@FilePrefs) { ops.forEach { it() }; flush() } }
        override fun commit(): Boolean = runCatching { apply() }.isSuccess
    }
}

/** Куда «отправляет» startActivity: настраивается приложением (буфер обмена, браузер). */
fun interface IntentHandler { fun handle(intent: Intent) }

open class Context(val filesDir: File) {
    companion object { const val MODE_PRIVATE = 0 }
    val contentResolver = ContentResolver()
    val packageName: String = "com.volna.music.desktop"
    @Volatile var intentHandler: IntentHandler? = null
    fun startActivity(intent: Intent) { intentHandler?.handle(intent.target()) }
    private val prefs = HashMap<String, FilePrefs>()
    @Synchronized fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        prefs.getOrPut(name) { FilePrefs(File(File(filesDir, "prefs"), "$name.properties")) }
}
