// ПОДМЕНА Font(@FontRes Int, …) из Android-версии Compose: читает шрифт из classpath по таблице com.volna.music.R.
package androidx.compose.ui.text.font

import com.volna.music.R

fun Font(resId: Int, weight: FontWeight = FontWeight.Normal, style: FontStyle = FontStyle.Normal): Font =
    androidx.compose.ui.text.platform.Font(resource = R.paths.getValue(resId), weight = weight, style = style)
