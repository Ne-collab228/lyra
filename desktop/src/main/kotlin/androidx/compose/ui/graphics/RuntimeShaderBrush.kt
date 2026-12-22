// ПОДМЕНА: на Android есть ShaderBrush(android.graphics.Shader); здесь для RuntimeShader-подмены кисть пересоздаёт шейдер Skia при отрисовке.
package androidx.compose.ui.graphics

import android.graphics.RuntimeShader
import androidx.compose.ui.geometry.Size

fun ShaderBrush(shader: RuntimeShader): ShaderBrush = object : ShaderBrush() {
    override fun createShader(size: Size): Shader = shader.toSkia().asComposeShader()
}
