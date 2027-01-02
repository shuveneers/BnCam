package com.bncam.core.quality

import com.bncam.data.settings.ProfileIspKeys

enum class PhotoPage(val title: String, val hint: String) {
    LIGHT("Light", "Brightness, contrast, highlights, shadows and endpoints"),
    COLOR("Color", "Saturation, warmth, tint and selective color"),
    DETAIL("Detail", "Local contrast and texture"),
    EFFECTS("Effects", "Photographic effects")
}

// Wire order is shared with PhotographicProfile.h. Append entries, never reorder.
// The existing saturation key is last and intentionally excluded from the new native vector.
enum class PhotoControl(val page: PhotoPage, val title: String, val hint: String, val gain: Boolean = false) {
    BRIGHTNESS(PhotoPage.LIGHT, "Brightness", "Shift display brightness without changing sensor exposure."),
    CONTRAST(PhotoPage.LIGHT, "Contrast", "Change the separation of darker and lighter tones."),
    HIGHLIGHTS(PhotoPage.LIGHT, "Highlights", "Shape bright surfaces and reflections."),
    SHADOWS(PhotoPage.LIGHT, "Shadows", "Reveal or deepen shadow detail."),
    WHITE_POINT(PhotoPage.LIGHT, "White Point", "Adjust the bright endpoint. Positive values can clip bright areas."),
    BLACK_POINT(PhotoPage.LIGHT, "Black Point", "Increase to deepen dark surfaces. Decrease for softer blacks."),
    WARMTH(PhotoPage.COLOR, "Warmth", "Move between cooler and warmer color."),
    TINT(PhotoPage.COLOR, "Tint", "Shift the green and magenta balance."),
    SKIN(PhotoPage.COLOR, "Skin Tone", "Adjust warm skin-like colors without face detection."),
    BLUE(PhotoPage.COLOR, "Blue Tone", "Adjust blue and cyan colors."),
    POP(PhotoPage.DETAIL, "Pop", "Emphasize local contrast. Sharpening and denoise remain in Original settings.", true),
    VIGNETTE(PhotoPage.EFFECTS, "Vignette", "Shade the edges of the frame.", true),
    TONE(PhotoPage.LIGHT, "Tone", "Balance dark and light areas. -1 is off, 0 is standard and +1 adds a little more lift and highlight protection."),
    SATURATION(PhotoPage.COLOR, "Saturation", "Shared with Original settings. Zero retains the BnCam baseline.");

    val key get() = if (this == SATURATION) ProfileIspKeys.PRESENCE_SATURATION else "photo_v1_" + name.lowercase()
    val minimum get() = if (gain) 0f else -1f
    // Keep photo_v1_tone in physical strength units. Existing overrides and
    // portable profiles retain their exact appearance, including explicit Off.
    val defaultStrength get() = if (this == TONE) 1f else 0f
    fun safe(value: Float): Float = when {
        !value.isFinite() -> defaultStrength
        this == TONE -> value.coerceIn(0f, 1f + TONE_EXTENSION)
        else -> value.coerceIn(minimum, 1f)
    }

    fun sliderValue(stored: Float): Float {
        val strength = safe(stored)
        if (this != TONE) return strength
        val delta = strength - 1f
        return if (delta <= 0f) delta else (delta / TONE_EXTENSION).coerceAtMost(1f)
    }

    fun strengthAt(slider: Float): Float {
        if (!slider.isFinite()) return defaultStrength
        if (this != TONE) return safe(slider)
        val x = slider.coerceIn(-1f, 1f)
        return 1f + if (x <= 0f) x else TONE_EXTENSION * x
    }

    companion object {
        private const val TONE_EXTENSION = .15f
        val nativeControls = entries.filterNot { it == SATURATION }
        val byKey = entries.associateBy { it.key }
    }
}

data class PhotographicProfile private constructor(private val values: List<Float>) {
    val whitePoint: Float get() = values[PhotoControl.WHITE_POINT.ordinal]
    fun transport(): FloatArray = values.toFloatArray()
    fun parameters() = PhotoControl.nativeControls.associate { it.key to values[it.ordinal] }
    companion object {
        fun from(source: Map<String, Float>) = PhotographicProfile(
            PhotoControl.nativeControls.map { it.safe(source[it.key] ?: it.defaultStrength) }
        )
        val Neutral = from(mapOf(PhotoControl.TONE.key to 0f))
    }
}

/** A late calibration build must not overwrite an edit or resurrect a previous registration. */
internal class PreviewPhotoState {
    private var registration = 0L
    private var profileId: String? = null
    private var plan: PhotographicProfile? = null

    fun bind(id: String, token: Long) {
        registration = token
        if (id != profileId) plan = null
        profileId = id
    }

    fun update(id: String, token: Long, value: PhotographicProfile): Boolean {
        if (id != profileId || token != registration) return false
        plan = value
        return true
    }

    fun resolve(id: String, fallback: PhotographicProfile): PhotographicProfile =
        if (id == profileId) plan ?: fallback else fallback
}
