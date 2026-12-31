package com.volna.music.ui.season

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.volna.music.desktop.platform.createScreenState
import com.volna.music.desktop.platform.savesPower
import com.volna.music.desktop.ui.LocalDesktopContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val screen by lazy { createScreenState {} }

/**
 * Windows: true, когда снегу идти незачем — экономия заряда или выключенные анимации в системе, компьютер заблокирован,
 * монитор погашен или окно целиком закрыто другим. Свёрнутое и спрятанное в трей окно видно по жизненному циклу.
 */
@Composable
fun rememberPowerSave(): Boolean {
    val container = LocalDesktopContainer.current
    val off by produceState(false, container) {
        while (true) {
            value = withContext(Dispatchers.IO) {
                savesPower() || screen.sessionLocked() || screen.displayOff() || screen.covered(container.windowHandle)
            }
            delay(3_000)
        }
    }
    return off
}
