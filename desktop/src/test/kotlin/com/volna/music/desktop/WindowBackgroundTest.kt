package com.volna.music.desktop

import com.volna.music.desktop.ui.paintWindowBackground
import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.Color
import javax.swing.JPanel
import javax.swing.JRootPane

class WindowBackgroundTest {
    @Test fun paintsWholeTreeWithoutWindow() {
        val root = JRootPane()
        val layer = JPanel()
        (root.contentPane as JPanel).add(layer)
        paintWindowBackground(root, 0xFF101214.toInt())
        for (c in listOf(root, root.layeredPane, root.contentPane, layer)) assertEquals(Color(0x10, 0x12, 0x14), c.background)
    }
}
