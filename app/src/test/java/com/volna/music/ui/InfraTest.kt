package com.volna.music.ui

import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class InfraTest {
    @get:Rule val rule = createComposeRule()
    @Test fun shot() {
        rule.setContent { Text("Привет, Волна") }
        rule.onRoot().captureRoboImage("/tmp/claude-0/s/819264469512/scratchpad/infra.png")
    }
}
