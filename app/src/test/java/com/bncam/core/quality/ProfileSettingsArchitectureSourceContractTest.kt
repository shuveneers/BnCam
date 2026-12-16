package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileSettingsArchitectureSourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/java/com/bncam/ui/navigation/AppNavigation.kt").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")

    @Test
    fun lensHardwareNoiseModelRemainsOutsidePortableProfileV3() {
        val app = appDir()
        val screen = File(app, "src/main/java/com/bncam/ui/screens/settings/lens_profiles/NoiseModelSettingsScreen.kt").readText()
        val resolver = File(app, "src/main/java/com/bncam/core/quality/LibpatcherProfileResolver.kt").readText()
        assertTrue(screen.contains("Physical noise model"))
        assertTrue(screen.contains("ManualNoiseModelCard("))
        assertFalse(resolver.contains("lens_noise_a"))
        assertFalse(resolver.contains("lens_noise_b"))
    }

    @Test
    fun profileOverviewKeepsManagementAndOneTuningDestination() {
        val dir = File(appDir(), "src/main/java/com/bncam/ui/screens/settings/lens_profiles")
        val editor = File(dir, "ProfileEditScreen.kt").readText()
        val titles = listOf("Profile title", "Capture mode", "Buffer Type / Pipeline", "Original settings", "Profile export/import")
        val positions = titles.map { editor.indexOf("title = \"$it\"") }
        assertTrue(positions.all { it >= 0 } && positions == positions.sorted())
        val page = File(dir, "ProfileTuningSubScreens.kt").readText().substringBefore("fun ProfileImportExportScreen")
        assertTrue(page.contains("SettingsTopicScaffold(\"Original settings\""))
        assertTrue(page.split("SettingsTopicScaffold(").size == 2)
        listOf("CaptureExposureSection(", "FusionSection(", "RAW Processing", "DenoiseSection(",
            "ProfileAwbSection(", "Sharpness & Detail", "Verified Image Adjustments", "JpegSection(")
            .forEach { assertTrue(it, page.contains(it)) }
    }

    @Test
    fun obsoleteRoutesAreAbsent() {
        val nav = File(appDir(), "src/main/java/com/bncam/ui/navigation/AppNavigation.kt").readText()
        assertTrue(nav.contains("route = Routes.PROFILE_ORIGINAL"))
        for (route in listOf("CURVES","SHARPNESS","DENOISE","AWB","PRESENCE","LIGHT_SHADOW","CAPTURE_EXPOSURE")) {
            assertFalse(nav.contains("PROFILE_$route"))
        }
    }

    @Test
    fun neuralDenoiseIsTheSingleProfileNoisePage() {
        val app = appDir()
        val keys = File(app, "src/main/java/com/bncam/data/settings/ProfileLensTuningSettings.kt").readText()
        val config = File(app, "src/main/java/com/bncam/core/quality/RenderQualityConfig.kt").readText()
        val resolver = File(app, "src/main/java/com/bncam/core/quality/LibpatcherProfileResolver.kt").readText()
        val ui = File(app, "src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt").readText()

        assertFalse(keys.contains("SPECTRA_STRENGTH"))
        assertFalse(resolver.contains("ProfileIspKeys.SPECTRA_STRENGTH"))
        assertTrue(config.contains("MASTER_AUTHORITY"))
        assertTrue(config.contains("get() = if (spectraEnabled) SpectraProfileDefaults.MASTER_AUTHORITY else 0f"))
        val neuralBlock = ui.substringAfter("fun DenoiseSection").substringBefore("fun FusionSection")
        assertTrue(neuralBlock.contains("title = \"Neural Denoise\""))
        assertFalse(neuralBlock.contains("key = ProfileIspKeys.NEURAL_DENOISE_STRENGTH"))
        assertFalse(neuralBlock.contains("title = \"Strength\""))
        assertFalse(neuralBlock.contains("ProfileIspKeys.NEURAL_ADAPTIVE_RESPONSE"))
        assertFalse(neuralBlock.contains("title = \"Adaptive Response\""))
        assertTrue(neuralBlock.contains("ProfileIspKeys.SPECTRA_LUMA"))
        assertTrue(neuralBlock.contains("ProfileIspKeys.SPECTRA_CHROMA"))
        assertTrue(neuralBlock.contains("ProfileIspKeys.SPECTRA_DETAIL"))
        assertTrue(neuralBlock.contains("ProfileIspKeys.SPECTRA_LOW_FREQUENCY"))
        assertFalse(neuralBlock.contains("NoiseModelSource"))
        assertFalse(neuralBlock.contains("Manual ISO"))
        assertFalse(neuralBlock.contains("title = \"Dynamic ISO\""))
        assertFalse(ui.contains("fun ProfileSpectraSettingsScreen"))
    }

    @Test
    fun profileExportKeepsAwbAndFusionButExcludesHardwareAndCurves() {
        val app = appDir()
        val resolver = File(app, "src/main/java/com/bncam/core/quality/LibpatcherProfileResolver.kt").readText()
        val repo = File(app, "src/main/java/com/bncam/data/settings/SettingsRepository.kt").readText()
        val editor = File(app, "src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileEditScreen.kt").readText()
        val subScreens = File(app, "src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileTuningSubScreens.kt").readText()

        assertTrue(resolver.contains("ProfileAwbSettingKeys.portableSpecs()"))
        assertTrue(subScreens.contains("ProfileAwbSection(profileId)"))
        assertFalse(editor.contains("onNavigateToAwb"))
        assertFalse(resolver.contains("CaptureSettingKeys.ALIGNMENT_METHOD"))
        assertTrue(resolver.contains("CaptureSettingKeys.FUSION_FRAMES_RAW10"))
        assertFalse(resolver.contains("ProfileCurveDefaults"))
        assertFalse(resolver.contains("CaptureSettingKeys.DNG_MASTER_FRAMES_RAW10"))
        assertFalse(resolver.contains("CaptureSettingKeys.DNG_MASTER_FRAMES_RAW_SENSOR"))
        assertTrue(repo.contains("readPortableEffectiveProfileSnapshot"))
        assertTrue(repo.contains("includePortableDefaults = true"))
        assertTrue(subScreens.contains("title = \"JPEG quality\""))
        assertTrue(subScreens.contains("valueRange = 80f..100f"))
    }

    @Test
    fun yuvIspSettingsRemainConsumedInFastAndComputePaths() {
        val app = appDir()
        val imageUtils = File(app, "src/main/java/com/bncam/core/engine/ImageUtils.kt").readText()
        val bridge = File(app, "src/main/cpp/native-lib.cpp").readText()
        val nativeConfig = File(app, "src/main/cpp/NativeRenderQualityConfig.h").readText()

        assertTrue(imageUtils.contains("resolveYuvLiveAwbCompensation"))
        assertTrue(imageUtils.contains("targetGains = calibration?.effectiveWbGains"))
        assertTrue(bridge.contains("applyYuvProfileRgbAdjustments(bgrMat, qualityConfig)"))
        assertFalse(bridge.contains("applyYuvProfileRgbAdjustments(bgrMat, rawCfg)"))
        assertTrue(bridge.contains("profileColorSaturation"))
        assertTrue(nativeConfig.contains("profileYuvWbRed"))
    }
}
