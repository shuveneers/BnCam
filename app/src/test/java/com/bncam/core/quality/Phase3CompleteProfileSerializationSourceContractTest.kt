package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3CompleteProfileSerializationSourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/java/com/bncam/data/settings/SettingsRepository.kt").isFile }
        ?: error("Cannot locate app module")

    @Test
    fun `bnc export materializes every portable profile setting`() {
        val app = appDir()
        val repo = File(app, "src/main/java/com/bncam/data/settings/SettingsRepository.kt").readText()
        val resolver = File(app, "src/main/java/com/bncam/core/quality/LibpatcherProfileResolver.kt").readText()

        assertTrue(repo.contains("includePortableDefaults = true"))
        assertTrue(repo.contains("readPortableEffectiveProfileSnapshot"))
        assertTrue(repo.contains("missingPortableDefaults"))
        assertTrue(repo.contains("hardwareCalibrationIncluded"))

        val specs = LibpatcherProfileResolver.allProfileSettingSpecs()
        assertTrue(specs.size == 30 && specs.all { it.portableDefault != null })
        assertTrue(specs.map { it.key }.distinct().size == specs.size)
        assertTrue(resolver.contains("renderSpecs + captureSpecs + ProfileAwbSettingKeys.portableSpecs()"))
        assertTrue(repo.contains("ProfilePreferences.contract(specs)"))
        assertFalse(resolver.contains("ProfileCurveDefaults"))
        assertFalse(resolver.contains("legacyNoiseCompatibilitySpecs"))
        assertFalse(resolver.contains("plannedProfileSettingSpecs"))
    }

    @Test
    fun `bnc import replaces stale portable slot state atomically but preserves hardware boundary`() {
        val app = appDir()
        val repo = File(app, "src/main/java/com/bncam/data/settings/SettingsRepository.kt").readText()
        val editor = File(app, "src/main/java/com/bncam/ui/screens/settings/lens_profiles/ProfileEditScreen.kt").readText()

        assertTrue(repo.contains("val decoded = BncProfileCodec.decode(raw, safeSpecs)"))
        assertTrue(repo.contains("context.dataStore.edit { preferences ->"))
        assertTrue(repo.contains("hardwareCalibrationIncluded = false"))
        assertTrue(!repo.contains("suspend fun importProfileSettingsJson("))
        assertTrue(editor.contains("repo.getProfileNameFlow(profileId, initialName)"))
        assertTrue(!editor.contains("repo.setProfileString(profileId, \"profile_name\", tempName)"))
    }
}
