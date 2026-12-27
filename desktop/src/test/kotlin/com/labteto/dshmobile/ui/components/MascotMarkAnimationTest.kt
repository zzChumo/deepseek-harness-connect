package com.labteto.dshmobile.ui.components

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.ui.theme.DshTheme
import com.labteto.dshmobile.ui.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.SwingUtilities

@OptIn(ExperimentalComposeUiApi::class)
class MascotMarkAnimationTest {

    @Test
    fun staticStatesAndDisabledIdleDoNotScheduleFrameInvalidations() {
        for ((state, animate) in listOf(
            MascotState.Idle to false,
            MascotState.Done to true,
            MascotState.Offline to true,
            MascotState.NeedsYou to true,
        )) {
            SwingUtilities.invokeAndWait {
                val scene = ImageComposeScene(width = 64, height = 64, density = Density(1f)) {
                    DshTheme(ThemePreference.LIGHT) {
                        MascotMark(size = 30.dp, state = state, animate = animate)
                    }
                }
                try {
                    scene.render(0L)
                    scene.render(16_000_000L)
                    assertFalse(
                        "expected no infinite frame invalidations for state=$state animate=$animate",
                        scene.hasInvalidations(),
                    )
                } finally {
                    scene.close()
                }
            }
        }
    }

    @Test
    fun animatedWorkingStateUpdatesFramesWithoutRecomposingParent() {
        SwingUtilities.invokeAndWait {
            var compositions = 0
            val scene = ImageComposeScene(width = 64, height = 64, density = Density(1f)) {
                DshTheme(ThemePreference.LIGHT) {
                    SideEffect { compositions++ }
                    MascotMark(size = 30.dp, state = MascotState.Working, animate = true)
                }
            }
            try {
                scene.render(0L)
                val afterInitial = compositions
                scene.render(16_000_000L)
                scene.render(32_000_000L)
                scene.render(120_000_000L)
                assertTrue("expected active Working state to keep scheduling animation frames", scene.hasInvalidations())
                assertEquals("expected animation ticks not to recompose host scope", afterInitial, compositions)
            } finally {
                scene.close()
            }
        }
    }
}
