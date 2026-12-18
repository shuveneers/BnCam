package com.bncam

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.bncam.ui.components.SettingToggleRow
import com.bncam.ui.components.SettingValueRow
import com.bncam.ui.screens.settings.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SettingsLayoutConnectedTest {
    @get:Rule val ui = createComposeRule()

    @Test fun marginsAndControlsSurviveNarrowScreensAndLargeText() {
        var width by mutableIntStateOf(320)
        var scale by mutableFloatStateOf(1f)
        var checked by mutableStateOf(false)
        var changes = 0
        val title = "Advanced sensor noise calibration"
        val current = "System · model not calibrated"
        ui.setContent {
            // One pixel per dp makes the width matrix independent of the test device density.
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                Box(Modifier.width(width.dp)) {
                    SettingsTopicScaffold(title, {}) {
                        SettingsCard("Hardware", interaction = Modifier.testTag("card")) {
                            SettingValueRow("Noise model", "Physical sensor noise model", current) {}
                            SettingToggleRow("Horizon leveler", "Show the level", checked) {
                                checked = it
                                changes++
                            }
                        }
                        SettingsActionButton("Reset settings", standalone = true, destructive = true) {}
                    }
                }
            }
        }
        for (w in listOf(320, 360, 393, 412, 480)) {
            for (font in listOf(1f, 1.15f, 1.3f, 1.6f)) {
                ui.runOnIdle { width = w; scale = font }
                val card = ui.onNodeWithTag("card").fetchSemanticsNode().boundsInRoot
                val row = ui.onNodeWithText("Noise model").fetchSemanticsNode().boundsInRoot
                val toggle = ui.onNode(isToggleable()).fetchSemanticsNode().boundsInRoot
                val action = ui.onNodeWithText("Reset settings").performScrollTo().fetchSemanticsNode().boundsInRoot
                assertEquals((w - 32).toFloat(), card.width, 1f)
                assertEquals(card.left, action.left, 1f)
                assertEquals(card.right, action.right, 1f)
                for (bounds in listOf(row, toggle)) {
                    assertEquals(card.left + 16, bounds.left, 1f)
                    assertEquals(card.right - 16, bounds.right, 1f)
                    assertTrue(bounds.height >= 48)
                }
                val label = ui.onNodeWithText("Noise model", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val value = ui.onNodeWithText(current, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                assertFalse(label.overlaps(value))
                ui.onNodeWithText(title).assertIsDisplayed()
            }
        }
        ui.onNode(isToggleable()).assertIsOff().performClick().assertIsOn()
        ui.runOnIdle { assertEquals(1, changes) }
    }

    @Test fun longSelectionListCanScrollToAndSelectTheLastOption() {
        var selected by mutableIntStateOf(0)
        var open by mutableStateOf(true)
        ui.setContent {
            if (open) {
                SettingsSelectionDialog("Options", (0..60).toList(), selected,
                    { "Option $it" }, { open = false }, { selected = it })
            }
        }
        ui.onNodeWithText("Option 60").performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle {
            assertEquals(60, selected)
            assertFalse(open)
        }
    }

    @Test fun appTextEditorCanBeCancelledWithoutSaving() {
        ui.setContent { AppSettingsScreen("layout_test_profile_1") {} }
        ui.onNodeWithText("Photo prefix").performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performClick().performTextReplacement("draft")
        ui.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText("Photo prefix").assertIsDisplayed()
    }
}
