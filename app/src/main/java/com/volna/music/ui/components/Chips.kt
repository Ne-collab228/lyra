package com.volna.music.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.volna.music.ui.theme.Aura
import com.volna.music.ui.theme.volna

/** Фирменный градиент Lyra: #2EE6C5 → #4FB2F5 → #8B7CFF. */
@Composable
fun brandBrush(): Brush = Brush.linearGradient(MaterialTheme.volna.brand)

/** Чип-пилюля: выбран — заливка фирменным градиентом, иначе стеклянная обводка. */
@Composable
fun PillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    height: androidx.compose.ui.unit.Dp = 44.dp,
) {
    val haptic = LocalHapticFeedback.current
    val content by animateColorAsState(
        if (selected) Color(0xFF06141A) else MaterialTheme.colorScheme.onSurface, tween(150), label = "chipFg",
    )
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) com.volna.music.ui.theme.Motion.PressScale else if (selected) 1.03f else 1f,
        com.volna.music.ui.theme.Motion.press(), label = "chipScale",
    )
    val light = !MaterialTheme.volna.isDark
    Row(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .heightIn(min = height)
            .clip(CircleShape)
            .then(
                if (selected) Modifier.background(brandBrush())
                else Modifier.background(if (light) Color(0x0F000000) else Color(0x14FFFFFF)).border(
                    BorderStroke(1.dp, if (light) Color(0x22000000) else Color(0x24FFFFFF)), CircleShape,
                ),
            )
            .selectable(selected = selected, role = Role.Button, interactionSource = source, indication = null, onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onClick()
            })
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp), tint = content)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, style = MaterialTheme.typography.labelLarge, color = content)
    }
}
