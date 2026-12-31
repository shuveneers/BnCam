package com.bncam.core.quality

/**
 * Named neural-denoise characters are transparent projections onto the four
 * user-visible shaping controls. There is no hidden preset state: editing any control
 * after selecting a character naturally resolves back to Custom.
 *
 * Adaptive response is intentionally not a profile control. When Neural Denoise is enabled,
 * sigma/SNR adaptation runs at full authority (1.0) for every character.
 */
data class SpectraProfileCharacterValues(
    val luma: Float,
    val chroma: Float,
    val detailProtection: Float,
    val lowFrequency: Float
) {
    fun array() = floatArrayOf(luma, chroma, detailProtection, lowFrequency)
}

data class SpectraProfileState(
    val enabled: Boolean = false,
    val values: SpectraProfileCharacterValues = SpectraProfileDefaults.values()
) {
    // Only an explicit switch from Off to On starts a new adjustment.
    // Reopening a saved profile must never erase its numeric controls.
    fun toggle(on: Boolean) = when {
        on == enabled -> this
        on -> SpectraProfileState(enabled = true)
        else -> copy(enabled = false)
    }
}

data class SpectraProfileCharacter(
    val name: String,
    val description: String,
    val values: SpectraProfileCharacterValues
)

object SpectraProfileDefaults {
    const val ENABLED = false

    // Neural On/Off owns the global writeback gate. When enabled, master authority and
    // sigma/SNR adaptive response are both fixed at 100%.
    const val MASTER_AUTHORITY = 1.00f
    const val ADAPTIVE_RESPONSE = 1.00f

    // Signed displacement around an active midpoint. The native projection
    // maps 0 to 0.5 on each component, with no change to legacy signed keys.
    const val LUMA = 0f
    const val CHROMA = 0f
    const val DETAIL_PROTECTION = 0f
    const val LOW_FREQUENCY = 0f

    // Legacy persistence default only. No legacy Dynamic-ISO value participates in runtime.
    const val STRENGTH = 0.00f

    fun values(): SpectraProfileCharacterValues = SpectraProfileCharacterValues(
        luma = LUMA,
        chroma = CHROMA,
        detailProtection = DETAIL_PROTECTION,
        lowFrequency = LOW_FREQUENCY
    )
}

object SpectraProfileCharacters {
    const val CUSTOM = "Custom"

    val base = SpectraProfileCharacter(
        "Base", "All sliders at zero. Gentle cleanup with room to adjust in either direction.",
        SpectraProfileDefaults.values()
    )
    val natural = SpectraProfileCharacter(
        "Natural", "Balanced grain and colour cleanup for everyday photographs.",
        SpectraProfileCharacterValues(0.20f, 0.60f, 0.35f, 0.60f)
    )
    val detail = SpectraProfileCharacter(
        "Detail", "Preserve fine texture and colour edges in hair, leaves and fabric.",
        SpectraProfileCharacterValues(-0.24f, 0.40f, 0.80f, 0.30f)
    )
    val night = SpectraProfileCharacter(
        "Night", "Reduce broad colour patches in shadows while protecting edges.",
        SpectraProfileCharacterValues(0.30f, 0.90f, 0.40f, 0.92f)
    )

    val presets = listOf(natural, detail, night)
    val choices = listOf(base) + presets
    val names = choices.map { it.name }

    fun byName(name: String): SpectraProfileCharacter? = choices.firstOrNull { it.name == name }

    fun infer(values: SpectraProfileCharacterValues, tolerance: Float = 0.0001f): String {
        val safeTolerance = tolerance.coerceAtLeast(0f)
        return choices.firstOrNull { preset -> preset.values.near(values, safeTolerance) }?.name ?: CUSTOM
    }

    private fun SpectraProfileCharacterValues.near(other: SpectraProfileCharacterValues, tolerance: Float): Boolean =
        kotlin.math.abs(luma - other.luma) <= tolerance &&
            kotlin.math.abs(chroma - other.chroma) <= tolerance &&
            kotlin.math.abs(detailProtection - other.detailProtection) <= tolerance &&
            kotlin.math.abs(lowFrequency - other.lowFrequency) <= tolerance
}
