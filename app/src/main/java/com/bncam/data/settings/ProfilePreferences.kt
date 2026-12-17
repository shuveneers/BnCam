package com.bncam.data.settings

import androidx.datastore.preferences.core.*
import com.bncam.core.capture.FrameCapacityPolicy
import com.bncam.core.capture.FrameOrigin
import com.bncam.core.quality.DefaultIspProfile
import com.bncam.core.quality.DemosaicMode
import com.bncam.core.quality.LibpatcherProfileResolver

/** All reads use one DataStore revision. No wildcard profile-prefix deletion. */
internal object ProfilePreferences {
    private val schema = LibpatcherProfileResolver
    val legacyCounts = mapOf(
        CaptureSettingKeys.FUSION_FRAMES_YUV to CaptureSettingKeys.LEGACY_JPEG_FRAMES_YUV,
        CaptureSettingKeys.FUSION_FRAMES_RAW10 to CaptureSettingKeys.LEGACY_JPEG_FRAMES_RAW10,
        CaptureSettingKeys.FUSION_FRAMES_RAW_SENSOR to CaptureSettingKeys.LEGACY_JPEG_FRAMES_RAW_SENSOR
    )

    fun contract(specs: List<ProfileSettingSpec>): List<ProfileSettingSpec> {
        val canonical = schema.allProfileSettingSpecs()
        require(specs.toSet().containsAll(canonical)) { "Incomplete profile contract" }
        return canonical
    }

    fun read(prefs: Preferences, id: String, specs: List<ProfileSettingSpec>, defaults: Boolean): ProfileSettingsSnapshot {
        val floats = mutableMapOf<String, Float>()
        val ints = mutableMapOf<String, Int>()
        val strings = mutableMapOf<String, String>()
        val overrides = prefs[stringSetPreferencesKey("${id}_libpatcher_override_keys")].orEmpty()
        for (requested in specs) {
            val spec = schema.byKey[requested.key] ?: continue
            val key = spec.key
            val name = "${id}_$key"
            val fallback = spec.portableDefault.takeIf { defaults }
            // AWB and acquisition keys predate override flags. ISP sliders require an explicit override.
            val enabled = spec !in schema.renderSpecs || (!DefaultIspProfile.isDisabledProfileId(id) &&
                (key in overrides || key == DemosaicMode.PROFILE_KEY))
            when (spec.type) {
                ProfileSettingValueType.FLOAT -> (prefs[floatPreferencesKey(name)]?.takeIf { enabled && it.isFinite() }
                    ?: fallback?.toFloat())?.let { floats[key] = it }
                ProfileSettingValueType.INT -> {
                    val current = prefs[intPreferencesKey(name)]?.takeIf { enabled && (key !in legacyCounts || it > 0) }
                    val effective = current ?: legacyCounts[key]?.let { prefs[intPreferencesKey("${id}_$it")] }
                    (effective ?: fallback?.toInt())?.let { ints[key] = it }
                }
                ProfileSettingValueType.STRING -> (prefs[stringPreferencesKey(name)]?.takeIf { enabled } ?: fallback)
                    ?.let { strings[key] = it }
                ProfileSettingValueType.BOOLEAN -> error("No boolean in the profile schema")
            }
        }
        return sanitize(ProfileSettingsSnapshot(floatValues = floats, intValues = ints, stringValues = strings))
    }

    fun sanitize(input: ProfileSettingsSnapshot): ProfileSettingsSnapshot {
        val floats = input.floatValues.filterKeys { schema.byKey[it]?.type == ProfileSettingValueType.FLOAT }
            .mapValues { (key, value) ->
                val finite = value.takeIf(Float::isFinite) ?: schema.byKey.getValue(key).portableDefault!!.toFloat()
                when (key) {
                    ProfileAwbSettingKeys.RG_COEFFICIENT, ProfileAwbSettingKeys.BG_COEFFICIENT ->
                        finite.coerceIn(AwbCoefficientUiMapping.MIN_COEFFICIENT, AwbCoefficientUiMapping.MAX_COEFFICIENT)
                    ProfileAwbSettingKeys.MANUAL_GRGB_RATIO -> finite.coerceIn(0.5f, 2f)
                    ProfileAwbSettingKeys.PRESET_STRENGTH, ProfileIspKeys.DETAIL_SHARPENING_ANTI_ZIPPER -> finite.coerceIn(0f, 1f)
                    CaptureSettingKeys.CAPTURE_EV_BIAS -> finite.coerceIn(-2f, 2f)
                    else -> com.bncam.core.quality.PhotoControl.byKey[key]?.safe(finite) ?: finite.coerceIn(-1f, 1f)
                }
            }
        val ints = input.intValues.filterKeys { schema.byKey[it]?.type == ProfileSettingValueType.INT }
            .mapValues { (key, value) ->
                when (key) {
                    CaptureSettingKeys.JPEG_QUALITY -> value.coerceIn(80, 100)
                    ProfileIspKeys.SPECTRA_ENABLED -> value.coerceIn(0, 1)
                    ProfileAwbSettingKeys.PRESET_ID -> value.coerceIn(0, BnCamAwbPresetCatalog.all.lastIndex)
                    CaptureSettingKeys.FUSION_FRAMES_YUV -> value.coerceIn(2, FrameCapacityPolicy.maximumProcessingFrames(FrameOrigin.YUV))
                    CaptureSettingKeys.FUSION_FRAMES_RAW10 -> value.coerceIn(2, FrameCapacityPolicy.maximumProcessingFrames(FrameOrigin.RAW10))
                    CaptureSettingKeys.FUSION_FRAMES_RAW_SENSOR -> value.coerceIn(2, FrameCapacityPolicy.maximumProcessingFrames(FrameOrigin.RAW_SENSOR))
                    else -> value
                }
            }
        val strings = input.stringValues.filterKeys { schema.byKey[it]?.type == ProfileSettingValueType.STRING }
            .mapValues { (key, value) ->
                when (key) {
                    DemosaicMode.PROFILE_KEY -> DemosaicMode.forProfile(value).displayName
                    ProfileAwbSettingKeys.CUSTOM_POINTS -> value.take(LensAwbCalibrationSettings.MAX_POINTS * 64)
                    else -> value.take(256)
                }
            }
        return ProfileSettingsSnapshot(floatValues = floats, intValues = ints, stringValues = strings)
    }

    fun replace(prefs: MutablePreferences, id: String, input: ProfileSettingsSnapshot) {
        val values = sanitize(input)
        val flags = stringSetPreferencesKey("${id}_libpatcher_override_keys")
        // Retired values have no reader. Remove stale flags and old count aliases as well,
        // so sparse legacy imports and reset cannot resurrect earlier frame counts.
        prefs.remove(flags)
        legacyCounts.values.forEach { prefs.remove(intPreferencesKey("${id}_$it")) }
        val overrides = mutableSetOf<String>()
        for (spec in schema.allProfileSettingSpecs()) {
            val key = spec.key
            val name = "${id}_$key"
            val default = requireNotNull(spec.portableDefault)
            val overridden = when (spec.type) {
                ProfileSettingValueType.FLOAT -> {
                    val stored = values.floatValues[key]
                    prefs[floatPreferencesKey(name)] = stored ?: default.toFloat()
                    stored != null
                }
                ProfileSettingValueType.INT -> {
                    val stored = values.intValues[key]
                    prefs[intPreferencesKey(name)] = stored ?: default.toInt()
                    stored != null
                }
                ProfileSettingValueType.STRING -> {
                    val stored = values.stringValues[key]
                    prefs[stringPreferencesKey(name)] = stored ?: default
                    stored != null
                }
                ProfileSettingValueType.BOOLEAN -> error("No boolean in the profile schema")
            }
            if (overridden && spec in schema.renderSpecs) overrides += key
        }
        if (overrides.isNotEmpty()) prefs[flags] = overrides
    }
}
