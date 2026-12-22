// ПОДМЕНА painterResource(@DrawableRes Int): векторный drawable из classpath по таблице com.volna.music.R.
package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import com.volna.music.R

@Composable
fun painterResource(id: Int): Painter = painterResource(R.paths.getValue(id))
