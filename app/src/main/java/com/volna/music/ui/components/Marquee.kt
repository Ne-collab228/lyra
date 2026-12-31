package com.volna.music.ui.components

import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.volna.music.ui.theme.LocalMotionEnabled

/**
 * Однострочный текст с бегущей строкой: если не влезает, плавно прокручивается по кругу
 * с паузой в начале; короткий текст стоит на месте.
 *
 * [active] = false (например, мини-плеер скрыт под раскрытым плеером) или выключенные
 * анимации в настройках — прокрутки нет, текст обрезается многоточием, как раньше.
 * Ширина родителя должна быть ограничена (weight / fillMaxWidth), иначе прокручивать нечего.
 */
@Composable
fun ScrollingText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    active: Boolean = true,
    /** Поле вокруг букв внутри обрезки бегущей строки: без него тень режется прямоугольником. */
    bleed: PaddingValues = PaddingValues(0.dp),
) {
    val scroll = active && LocalMotionEnabled.current && !DesktopMotion.still // still бывает только на desktop
    Text(
        text, style = style, color = color, maxLines = 1,
        overflow = if (scroll) TextOverflow.Clip else TextOverflow.Ellipsis,
        modifier = (if (scroll) modifier.basicMarquee(
            iterations = Int.MAX_VALUE,
            animationMode = MarqueeAnimationMode.Immediately,
            repeatDelayMillis = 2_000,
            initialDelayMillis = 1_500,
            spacing = MarqueeSpacing.fractionOfContainer(1f / 4f),
            velocity = 32.dp,
        ) else modifier).padding(bleed),
    )
}
