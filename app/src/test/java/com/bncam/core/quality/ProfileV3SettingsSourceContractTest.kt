package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileV3SettingsSourceContractTest {
    private val root = File(System.getProperty("user.dir"))
    private fun source(path: String) = File(root, path).readText()

    @Test
    fun `neural denoise profile page is separate from physical noise model ownership`() {
        val ui = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt")
        val resolver = source("src/main/java/com/bncam/core/quality/LibpatcherProfileResolver.kt")
        val characters = source("src/main/java/com/bncam/core/quality/SpectraProfileCharacter.kt")
        val neuralBlock = ui.substringAfter("fun DenoiseSection").substringBefore("fun FusionSection")

        assertFalse(ui.contains("fun ProfileSpectraSettingsScreen"))
        assertTrue(neuralBlock.contains("title = \"Neural Denoise\""))
        assertFalse(neuralBlock.contains("key = ProfileIspKeys.NEURAL_DENOISE_STRENGTH"))
        assertFalse(neuralBlock.contains("title = \"Strength\""))
        assertFalse(neuralBlock.contains("ProfileIspKeys.NEURAL_ADAPTIVE_RESPONSE"))
        assertFalse(neuralBlock.contains("title = \"Adaptive Response\""))
        assertFalse(neuralBlock.contains("NoiseModelSource"))
        assertFalse(neuralBlock.contains("Manual ISO"))
        assertFalse(neuralBlock.contains("title = \"Dynamic ISO\""))
        val runtimeSpecs = resolver.substringAfter("fun runtimeProfileSettingSpecs").substringBefore("private fun legacyNoiseCompatibilitySpecs")
        assertFalse(runtimeSpecs.contains("ProfileIspKeys.SPECTRA_STRENGTH"))
        assertFalse(runtimeSpecs.contains("ProfileIspKeys.NEURAL_ADAPTIVE_RESPONSE"))
        assertTrue(characters.contains("MASTER_AUTHORITY = 1.00f"))
        assertTrue(characters.contains("ADAPTIVE_RESPONSE = 1.00f"))
        assertFalse(characters.contains("masterStrength"))
    }

    @Test
    fun `dng master count is app output owned and not profile owned`() {
        val appSettings = source("src/main/java/com/bncam/ui/screens/settings/AppSettingsScreen.kt")
        val recipe = source("src/main/java/com/bncam/core/capture/CaptureRecipeFactory.kt")
        val resolver = source("src/main/java/com/bncam/core/quality/LibpatcherProfileResolver.kt")
        val multi = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt")

        assertTrue(appSettings.contains("outputPolicy.producesRaw"))
        assertTrue(appSettings.contains("title = \"DNG master frame count\""))
        assertTrue(appSettings.contains("DngSourcePolicy.FUSED_RAW"))
        assertTrue(recipe.contains("repository.getOutputModeSettingsFlow().first().getConfigForOutputPolicy(outputPolicy)"))
        assertFalse(recipe.substringAfter("private suspend fun requestedDngMasterFrameCount(").substringBefore("private fun MultiFrameAlgorithmDescriptor").contains("DNG_MASTER_FRAMES_RAW"))
        assertFalse(resolver.contains("CaptureSettingKeys.DNG_MASTER_FRAMES_RAW10"))
        assertFalse(resolver.contains("CaptureSettingKeys.DNG_MASTER_FRAMES_RAW_SENSOR"))
        assertFalse(multi.substringAfter("fun FusionSection").substringBefore("fun ProfileCurveSettingsScreen").contains("DNG master frame count\","))
    }

    @Test
    fun plannedControlsAndCurveEditorsAreGone() {
        val ui = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt")
        val editor = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileEditScreen.kt")
        val resolver = source("src/main/java/com/bncam/core/quality/LibpatcherProfileResolver.kt")
        listOf("not connected", "Polysharp", "Gamma Contrast", "Color Fringe Suppression", "ProfileCurve",
            "plannedProfileSettingSpecs", "Accept all frames", "Dehaze", "Clarity").forEach {
            assertFalse(it, (ui + editor + resolver).contains(it, ignoreCase = true))
        }
    }

    @Test
    fun removedLocalToneBiasHasNoRuntimeField() {
        val config = source("src/main/java/com/bncam/core/quality/RenderQualityConfig.kt")
        assertFalse(config.contains("localToneBias", ignoreCase = true))
        assertFalse(LibpatcherProfileResolver.byKey.containsKey("tone_local_tone_bias"))
    }

    @Test
    fun longChoiceDialogsStillScroll() {
        val components = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/TuningScreenComponents.kt")
        assertTrue(components.contains(".heightIn(max = 420.dp)"))
        assertTrue(components.contains(".verticalScroll(rememberScrollState())"))
    }
}
