package com.bncam.ui.screens.settings.lens_profiles

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class Phase7ProfileControlSemanticsContractTest {
    private fun source(path: String): String {
        val roots = listOf(File("."), File("app"))
        val file = roots.asSequence().map { File(it, path) }.firstOrNull { it.isFile }
            ?: error("Missing source file: $path")
        return file.readText()
    }

    @Test
    fun signedProfileControlsUseSignedSliderContract() {
        val src = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt")
        val fields = mapOf("LUMA" to "luma", "CHROMA" to "chroma",
            "DETAIL" to "detailProtection", "LOW_FREQUENCY" to "lowFrequency")
        val slider = src.substringAfter("private fun SpectraSlider").substringBefore("fun FusionSection")
        assertTrue(slider.contains("valueRange = -1f..1f"))
        for ((key, field) in fields) {
            assertTrue(src.contains("ProfileIspKeys.SPECTRA_$key to values.$field"))
            assertTrue(src.contains("values.copy($field = it)"))
        }
        val signedKeys = listOf("ProfileIspKeys.PRESENCE_SATURATION")
        signedKeys.forEach { key ->
            val keyIndex = src.indexOf("key = $key")
            assertTrue(keyIndex >= 0, "Missing profile control for $key")
            val blockStart = src.lastIndexOf("ProfileSignedSlider(", keyIndex)
            val competingBoostStart = src.lastIndexOf("ProfileBoostSlider(", keyIndex)
            assertTrue(blockStart > competingBoostStart, "$key must use ProfileSignedSlider")
        }
    }

    @Test
    fun sharpnessUiUsesIndependentControlsAndExplicitRanges() {
        val src = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt")
        val sharpness = src.substringAfter("Sharpness & Detail").substringBefore("Verified Image Adjustments")
        assertTrue(sharpness.substringBefore("ProfileRangeSlider(").contains("ProfileSignedSlider("))
        assertTrue(sharpness.contains("key = ProfileIspKeys.DETAIL_SHARPENING_AMOUNT"))
        for (suffix in listOf("EDGE", "DETAIL", "LEGIBILITY", "ANTI_ZIPPER")) {
            val marker = "key = ProfileIspKeys.DETAIL_SHARPENING_$suffix"
            val expected = if (suffix == "ANTI_ZIPPER") "0f..1f" else "-1f..1f"
            assertTrue(sharpness.contains(marker))
            assertTrue(sharpness.substringAfter(marker).substringBefore("formatter").contains("valueRange = $expected"))
        }
        assertTrue(!src.contains("Polysharp"))
        assertTrue(!src.contains("DETAIL_SHARPENING_MASKING"))
    }

    @Test
    fun neuralMasterAndAdaptiveResponseAreFixedBinaryRuntimeAuthorities() {
        val src = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt")
        val block = src.substringAfter("fun DenoiseSection").substringBefore("fun FusionSection")
        assertTrue(!block.contains("title = \"Strength\""))
        assertTrue(!block.contains("key = ProfileIspKeys.NEURAL_DENOISE_STRENGTH"))
        assertTrue(!block.contains("key = ProfileIspKeys.NEURAL_ADAPTIVE_RESPONSE"))
        assertTrue(!block.contains("title = \"Adaptive Response\""))
        val runtime = source("src/main/java/com/bncam/core/quality/RenderQualityConfig.kt")
        assertTrue(runtime.contains("if (spectraEnabled) SpectraProfileDefaults.MASTER_AUTHORITY else 0f"))
        assertTrue(runtime.contains("get() = SpectraProfileDefaults.ADAPTIVE_RESPONSE"))
        assertTrue(com.bncam.core.quality.SpectraProfileDefaults.MASTER_AUTHORITY == 1f)
        assertTrue(com.bncam.core.quality.SpectraProfileDefaults.ADAPTIVE_RESPONSE == 1f)
    }

    @Test
    fun profileHasOneNeuralDenoisePageAndNoNoiseModelIsoControls() {
        val src = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt")
        val editor = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt")
        val lensNoiseModel = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/NoiseModelSettingsScreen.kt")
        val neuralBlock = src.substringAfter("fun DenoiseSection").substringBefore("fun FusionSection")

        assertTrue(!src.contains("fun ProfileSpectraSettingsScreen"))
        assertTrue(neuralBlock.contains("title = \"Neural Denoise\""))
        assertTrue(neuralBlock.contains("title = \"Spectra\""))
        assertTrue(!neuralBlock.contains("title = \"Strength\""))
        assertTrue(neuralBlock.contains("SpectraSlider(\"Luma\""))
        assertTrue(neuralBlock.contains("SpectraSlider(\"Chroma\""))
        assertTrue(neuralBlock.contains("SpectraSlider(\"Detail Protection\""))
        assertTrue(neuralBlock.contains("SpectraSlider(\"Low Frequency Cleanup\""))
        assertTrue(!neuralBlock.contains("title = \"Adaptive Response\""))
        assertTrue(!neuralBlock.contains("Manual ISO"))
        assertTrue(!neuralBlock.contains("title = \"Dynamic ISO\""))
        assertTrue(lensNoiseModel.contains("DynamicIsoCard("))
        assertTrue(!lensNoiseModel.contains("Manual ISO"))
        assertTrue(editor.contains("title = \"Neural Denoise\""))
        assertTrue(!editor.contains("title = \"SPECTRA\""))
    }

    @Test
    fun awbIsProfileOwnedPortableStateAndNotLensHardwareUi() {
        val editor = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt")
        val lensUi = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/LensDetailScreen.kt")
        val awbUi = source("src/main/java/com/bncam/ui/screens/settings/lens_profiles/AwbCalibrationSettingsScreen.kt")
        val catalog = source("src/main/java/com/bncam/core/quality/LibpatcherProfileResolver.kt")
        val store = source("src/main/java/com/bncam/data/settings/ProfileAwbCalibrationSettingsStore.kt")

        assertTrue(editor.contains("ProfileAwbSection(profileId)"))
        assertTrue(!lensUi.contains("title = \"AWB\""))
        assertTrue(awbUi.contains("ProfileAwbCalibrationSettingsStore"))
        assertTrue(awbUi.contains("LensAwbCalibrationModes.AUTO"))
        assertTrue(awbUi.contains("Custom Import"))
        assertTrue(awbUi.contains("Import AWB calibration"))
        assertTrue(awbUi.contains("valueRange = -1.00f..1.00f"))
        assertTrue(!awbUi.contains("title = \"Authority status\""))
        assertTrue(catalog.contains("ProfileAwbSettingKeys.portableSpecs()"))
        assertTrue(store.contains("delta 20/21 migration"))
    }
}
