package com.bncam.data.profile

import androidx.datastore.preferences.core.*
import com.bncam.core.quality.LibpatcherProfileResolver
import com.bncam.data.settings.*
import org.junit.Assert.*
import org.junit.Test

class BncProfileCatalogSourceContractTest {
    private val specs = LibpatcherProfileResolver.allProfileSettingSpecs()
    private val retired = setOf(
            "base_bias",
            "curve_gamma_preset",
            "curve_sect_preset",
            "curve_tone_preset",
            "detail_nr_color",
            "detail_nr_color_detail",
            "detail_nr_color_smoothness",
            "detail_nr_luminance",
            "detail_nr_luminance_contrast",
            "detail_nr_luminance_detail",
            "detail_sharpening_masking",
            "detail_sharpening_method",
            "detail_sharpening_radius",
            "merge_max_shift",
            "multiframe_alignment_method",
            "multiframe_fusion_method",
            "neural_adaptive_response",
            "neural_denoise_strength",
            "polysharp_gain",
            "polysharp_macro_gain",
            "polysharp_max_detail",
            "polysharp_micro_gain",
            "polysharp_radius_large",
            "polysharp_radius_medium",
            "polysharp_radius_small",
            "presence_color_fringe_suppression",
            "presence_color_recovery",
            "presence_pop",
            "presence_vibrance",
            "selection_accept_all",
            "spectra_profile_dynamic_iso",
            "spectra_profile_strength",
            "tone_blacks",
            "tone_clarity",
            "tone_contrast",
            "tone_dehaze",
            "tone_exposure",
            "tone_gamma_contrast",
            "tone_highlights",
            "tone_local_tone_bias",
            "tone_shadows",
            "tone_whites"
    )

    @Test fun retiredInputsCannotSurviveLegacyOrCurrentImportEvenWithStaleFlags() {
        val stale = retired.joinToString(",") { """"$it":1""" }
        val settings = """{"floatValues":{$stale,"presence_saturation":0.5,"detail_sharpening_edge":-0.8,
            "awb_manual_grgb_ratio":1.75,"capture_ev_bias":1.5},
            "intValues":{"multiframe_jpeg_fusion_frames_raw10":6,"post_jpeg_quality":89},
            "stringValues":{"detail_sharpening_method":"Polysharp","demosaic_mode":"BnC Neural"}}"""
        val flat = """{"format":"BNCAM_PROFILE","schemaVersion":1,"profileUuid":"11111111-2222-4333-8444-555555555555",
            "profileName":"Test","settings":$settings}"""
        val legacy = """{"format":"BNCAM_PROFILE_SETTINGS_CONFIG","profiles":[{"activeIspSettings":$settings}]}"""
        val prefs = mutablePreferencesOf()
        for (raw in listOf(flat, legacy)) {
            val decoded = BncProfileCodec.decode(raw, specs)
            assertTrue(decoded.ignoredUnknownSettingKeys.containsAll(retired))
            prefs[stringSetPreferencesKey("slot_libpatcher_override_keys")] = retired
            retired.forEach { prefs[floatPreferencesKey("slot_$it")] = 1f }
            ProfilePreferences.replace(prefs, "slot", decoded.document.settings)
            val actual = ProfilePreferences.read(prefs, "slot", specs, true)
            assertEquals(43, actual.totalCount)
            assertEquals(0.5f, actual.floatValues["presence_saturation"]!!, 0f)
            assertEquals(-0.8f, actual.floatValues["detail_sharpening_edge"]!!, 0f)
            assertEquals(1.75f, actual.floatValues["awb_manual_grgb_ratio"]!!, 0f)
            assertEquals(1.5f, actual.floatValues["capture_ev_bias"]!!, 0f)
            assertEquals(6, actual.intValues["multiframe_fusion_frames_raw10"])
            assertEquals(89, actual.intValues["post_jpeg_quality"])
            assertEquals("Malvar", actual.stringValues["demosaic_mode"])
            val clean = BncProfileCodec.encode(decoded.document.copy(settings = actual))
            assertTrue(retired.none { clean.contains(it) })
            assertEquals(actual, BncProfileCodec.decode(clean, specs).document.settings)
            val prior = clean.replace(Regex("settingsSchemaVersion[^0-9]+3")) { it.value.dropLast(1) + "1" }
            assertNotEquals(prior, clean)
            val migrated = BncProfileCodec.decode(prior, specs)
            assertTrue(migrated.migrated)
            assertEquals(actual, migrated.document.settings)
        }
    }

    @Test fun currentCountsWinOverAliases() {
        for ((key, oldKey) in ProfilePreferences.legacyCounts) {
            val raw = """{"format":"BNCAM_PROFILE_SETTINGS_CONFIG","profiles":[{"settings":{
                "intValues":{"$key":5,"$oldKey":6}}}]}"""
            val ints = BncProfileCodec.decode(raw, specs).document.settings.intValues
            assertEquals(mapOf(key to 5), ints)
        }
    }
}
