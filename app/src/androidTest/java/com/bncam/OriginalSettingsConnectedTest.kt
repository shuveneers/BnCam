package com.bncam

import android.graphics.ImageFormat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bncam.core.engine.CaptureStrategy
import com.bncam.core.quality.*
import com.bncam.data.settings.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OriginalSettingsConnectedTest {
    @get:Rule val ui = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val lens = "profile_test_" + java.util.UUID.randomUUID()
    private val id = "${lens}_profile_1"

    @Test fun oneScrollablePage() {
        val repo = SettingsRepository(context)
        runBlocking {
            repo.setProfileFrameSource(id, "RAW10")
            repo.setProfileCaptureMode(id, CaptureStrategy.MULTI_FRAME_ZSL)
        }
        ui.setContent { com.bncam.ui.screens.settings.lens_profiles.OriginalSettingsScreen(lens, 1) {} }
        ui.onNodeWithText("Original settings").assertExists()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Demosaic").fetchSemanticsNodes().isNotEmpty() }
        listOf("Max exposure for a frame", "Fusion frame count", "Demosaic", "Luma", "R/G trim",
            "Global Sharpness", "Edge", "Anti-zipper", "Detail", "Legibility", "Saturation",
            "JPEG quality").forEach { ui.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        listOf("not connected", "Polysharp", "Vibrance", "Tone Curve", "Sharp Mask").forEach {
            ui.onNodeWithText(it, substring = true).assertDoesNotExist()
        }
    }

    @Test fun oldDataStoreAndPortableSettingsCannotReviveRetiredControls() = runBlocking {
        val repo = SettingsRepository(context)
        val specs = LibpatcherProfileResolver.allProfileSettingSpecs()
        repo.setProfileName(id, "Preserved")
        repo.setProfileFrameSource(id, "RAW_SENSOR")
        repo.setProfileStringOverride(id, "detail_sharpening_method", "Polysharp")
        repo.setProfileFloatOverride(id, "tone_exposure", 1f)
        repo.setProfileFloatOverride(id, "presence_pop", 1f)
        repo.setProfileFloatOverride(id, "presence_saturation", 0.2f)
        repo.setProfileFloatOverride(id, "detail_sharpening_edge", -0.75f)
        repo.setProfileIntOverride(id, "post_jpeg_quality", 94)
        repo.setProfileMultiFrameFusionFramesRaw10(id, 4)
        ProfileAwbCalibrationSettingsStore(context).set(id, LensAwbCalibrationSettings(rgCoefficient = 1.65f))
        val export = repo.exportProfileBnc(id, lens, "Preserved", "test", specs)
        assertFalse(export.contents.contains("presence_pop"))
        assertFalse(export.contents.contains("tone_exposure"))
        val target = "${lens}_profile_2"
        repo.importProfileBnc(export.contents, target, specs)
        val fresh = SettingsRepository(context)
        val resolved = RenderQualityConfig.snapshotPreferences(fresh, target, ImageFormat.RAW_SENSOR, CaptureStrategy.SINGLE_FRAME_ZSL)
        assertEquals(0.6f, resolved.colorTuning.nativeSaturation, 0f)
        assertEquals(-0.75f, resolved.detailTuning.edge, 0f)
        assertEquals(94, resolved.jpegQuality)
        assertEquals(4, fresh.getProfileMultiFrameFusionFramesRaw10Flow(target).first())
        assertEquals(1.65f, ProfileAwbCalibrationSettingsStore(context).get(target).rgCoefficient, 0f)
        fresh.resetOriginalSettings(target)
        val reset = RenderQualityConfig.snapshotPreferences(fresh, target, ImageFormat.RAW_SENSOR, CaptureStrategy.SINGLE_FRAME_ZSL)
        assertEquals(98, reset.jpegQuality)
        assertEquals(0.5f, reset.colorTuning.nativeSaturation, 0f)
        assertEquals(0f, reset.detailTuning.edge, 0f)
        assertEquals("Preserved", fresh.getProfileNameFlow(target, "other").first())
        assertEquals("RAW_SENSOR", fresh.getProfileFrameSourceFlow(target).first())
        assertEquals(94, fresh.getProfileInt(id, "post_jpeg_quality", 0).first())
    }
}
