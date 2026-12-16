package com.bncam.core.quality

/**
 * Single source of truth for the current technical ISP baseline.
 *
 * Disabled profiles always resolve to this baseline. Normal profiles inherit this baseline until a
 * user explicitly writes an override key for a setting.
 */
object DefaultIspProfile {
    const val VERSION = "DefaultIspProfile.v2-original-settings"
    const val NAME = "Current technical ISP baseline"

    fun isDisabledProfileId(profileId: String): Boolean {
        val normalized = profileId.trim().lowercase()
        return normalized.isBlank() ||
            normalized == "default" ||
            normalized == "disabled" ||
            normalized.endsWith("_disabled")
    }
}
