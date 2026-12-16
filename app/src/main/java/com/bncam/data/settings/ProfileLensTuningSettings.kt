package com.bncam.data.settings

import java.util.Locale

object ProfileIspKeys {
    const val SPECTRA_ENABLED = "spectra_profile_enabled"
    const val SPECTRA_LUMA = "spectra_profile_luma"
    const val SPECTRA_CHROMA = "spectra_profile_chroma"
    const val SPECTRA_DETAIL = "spectra_profile_detail"
    const val SPECTRA_LOW_FREQUENCY = "spectra_profile_low_frequency"
    const val PRESENCE_SATURATION = "presence_saturation"
    const val DETAIL_SHARPENING_AMOUNT = "detail_sharpening_amount"
    const val DETAIL_SHARPENING_EDGE = "detail_sharpening_edge"
    const val DETAIL_SHARPENING_ANTI_ZIPPER = "detail_sharpening_anti_zipper"
    const val DETAIL_SHARPENING_DETAIL = "detail_sharpening_detail"
    const val DETAIL_SHARPENING_LEGIBILITY = "detail_sharpening_legibility"
}

object ProfileDetailDefaults {
    const val AMOUNT = 0f
    const val EDGE_SHARPNESS = 0f
    const val ANTI_ZIPPER = 0f
    const val DETAIL = 0f
    const val LEGIBILITY = 0f
}

object LensHardwareTuningModes {
    const val OFF = "Off"
    const val AUTO = "Auto"
    const val MANUAL = "Manual"
}

data class LensNoiseModelSettings(
    val mode: String = LensHardwareTuningModes.OFF,
    /** Mosaic-position order: S0,O0,S1,O1,S2,O2,S3,O3; MONO uses the first pair. */
    val values: List<Double> = List(8) { 0.0 }
) {
    fun sanitized(): LensNoiseModelSettings {
        val safe = values.take(8).map { if (it.isFinite() && it >= 0.0) it else 0.0 }.toMutableList()
        while (safe.size < 8) safe += 0.0
        return copy(
            mode = when {
                mode.equals(LensHardwareTuningModes.AUTO, ignoreCase = true) -> LensHardwareTuningModes.AUTO
                mode.equals(LensHardwareTuningModes.MANUAL, ignoreCase = true) -> LensHardwareTuningModes.MANUAL
                else -> LensHardwareTuningModes.OFF
            },
            values = safe
        )
    }

    fun encoded(): String = sanitized().values.joinToString(",") { it.toString() }

    fun summary(cfaName: String, autoSource: String? = null): String = when (mode) {
        LensHardwareTuningModes.MANUAL ->
            "Manual · $cfaName · ${if (cfaName.startsWith("MONO")) "1-channel" else "4-channel"} S/O"
        LensHardwareTuningModes.AUTO -> "On · ${autoSource ?: "Camera2 metadata"}"
        else -> LensHardwareTuningModes.OFF
    }
}

data class LensBlackLevelSettings(
    val mode: String = LensHardwareTuningModes.AUTO,
    /** Mosaic-position order matching the sensor CFA's 2x2 tile. */
    val values: List<Double> = List(4) { 0.0 }
) {
    fun sanitized(): LensBlackLevelSettings {
        val safe = values.take(4).map { if (it.isFinite() && it >= 0.0) it else 0.0 }.toMutableList()
        while (safe.size < 4) safe += 0.0
        return copy(
            mode = if (mode == LensHardwareTuningModes.MANUAL) mode else LensHardwareTuningModes.AUTO,
            values = safe
        )
    }

    fun encoded(): String = sanitized().values.joinToString(",") { it.toString() }

    fun summary(autoSource: String? = null): String = if (mode == LensHardwareTuningModes.MANUAL) {
        "Manual · " + sanitized().values.joinToString(" / ") { formatDecimal(it) }
    } else {
        "Auto · ${autoSource ?: "Dynamic metadata"}"
    }
}

private fun formatDecimal(value: Double): String {
    val text = String.format(Locale.US, "%.4f", value)
    return text.trimEnd('0').trimEnd('.').ifBlank { "0" }
}

internal fun parseStoredDoubles(raw: String, count: Int): List<Double> {
    val fields = raw.split(',')
    return List(count) { index ->
        fields.getOrNull(index)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
    }
}
