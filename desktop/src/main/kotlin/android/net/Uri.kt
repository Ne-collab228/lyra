package android.net

class Uri private constructor(private val s: String) {
    override fun toString() = s
    companion object { @JvmStatic fun parse(s: String) = Uri(s) }
}
