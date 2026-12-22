// ПОДМЕНА android.graphics.RuntimeShader поверх Skia RuntimeEffect: AGSL из общего кода почти совпадает с SkSL,
// поэтому «шейдерный» фон «Приливов» работает и на desktop. Uniform-ы только float/float2/float3/float4.
package android.graphics

import org.jetbrains.skia.Data
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.Shader as SkShader
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RuntimeShader(private val source: String) {
    private val effect: RuntimeEffect = RuntimeEffect.makeForShader(source)
    private class U(val name: String, val size: Int, val offset: Int)
    private val layout: List<U>
    private val buffer: ByteBuffer

    init {
        val decl = Regex("""uniform\s+(?:float|half)([234]?)\s+(\w+)\s*;""")
        var off = 0
        layout = decl.findAll(source).map { m ->
            val n = m.groupValues[1].ifEmpty { "1" }.toInt()
            U(m.groupValues[2], n, off).also { off += n * 4 }
        }.toList()
        buffer = ByteBuffer.allocate(maxOf(off, 4)).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun put(name: String, vararg v: Float) {
        val u = layout.firstOrNull { it.name == name } ?: throw IllegalArgumentException("uniform $name")
        require(u.size == v.size) { "uniform $name: ожидалось ${u.size} значений" }
        v.forEachIndexed { i, f -> buffer.putFloat(u.offset + i * 4, f) }
    }

    fun setFloatUniform(name: String, v1: Float) = put(name, v1)
    fun setFloatUniform(name: String, v1: Float, v2: Float) = put(name, v1, v2)
    fun setFloatUniform(name: String, v1: Float, v2: Float, v3: Float) = put(name, v1, v2, v3)
    fun setFloatUniform(name: String, v1: Float, v2: Float, v3: Float, v4: Float) = put(name, v1, v2, v3, v4)

    /** Шейдер Skia с текущими значениями uniform-ов (вызывается при каждой отрисовке кисти). */
    fun toSkia(): SkShader = effect.makeShader(Data.makeFromBytes(buffer.array().copyOf()), null, null)
}
