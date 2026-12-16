package com.bncam.core.quality

import androidx.datastore.preferences.core.*
import com.bncam.data.settings.*
import org.junit.Assert.*
import org.junit.Test

class CurveRuntimeConfigTest {
    private val specs = LibpatcherProfileResolver.allProfileSettingSpecs()
    private val id = "lens_profile_1"

    @Test fun everyStoredCurveIsQuarantinedEvenWithOverrides() {
        val prefs = mutablePreferencesOf()
        val flags = mutableSetOf<String>()
        for ((kind, count) in mapOf("tone" to 16, "sect" to 7, "gamma" to 16)) {
            val preset = "curve_${kind}_preset"
            flags += preset
            prefs[stringPreferencesKey("${id}_$preset")] = "Manual"
            repeat(count) {
                val key = "curve_${kind}_point_${it.toString().padStart(2, '0')}"
                flags += key
                prefs[floatPreferencesKey("${id}_$key")] = 1f
            }
        }
        prefs[stringSetPreferencesKey("${id}_libpatcher_override_keys")] = flags
        assertEquals(ProfilePreferences.read(emptyPreferences(), id, specs, true),
            ProfilePreferences.read(prefs, id, specs, true))
    }

    @Test fun resetCannotReviveLegacyCountsOrLoseOtherProfiles() {
        val prefs = mutablePreferencesOf()
        val other = floatPreferencesKey("lens_profile_10_presence_saturation")
        val name = stringPreferencesKey("profile_name_$id")
        prefs[other] = 0.25f
        prefs[name] = "Retain"
        prefs[intPreferencesKey("${id}_multiframe_jpeg_fusion_frames_raw10")] = 6
        assertEquals(6, ProfilePreferences.read(prefs, id, specs, true).intValues["multiframe_fusion_frames_raw10"])
        ProfilePreferences.replace(prefs, id, ProfileSettingsSnapshot())
        assertEquals(ProfilePreferences.read(emptyPreferences(), id, specs, true),
            ProfilePreferences.read(prefs, id, specs, true))
        assertEquals("Retain", prefs[name])
        assertEquals(0.25f, prefs[other]!!, 0f)
    }
}
