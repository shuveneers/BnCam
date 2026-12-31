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
    TONE(PhotoPage.LIGHT, "Tone", "Lift shadows and soften bright areas while keeping midtones steady.", true),
    SATURATION(PhotoPage.COLOR, "Saturation", "Shared with Original settings. Zero retains the BnCam baseline.");

    val key get() = if (this == SATURATION) ProfileIspKeys.PRESENCE_SATURATION else "photo_v1_" + name.lowercase()
    val minimum get() = if (gain) 0f else -1f
    fun safe(value: Float) = if (value.isFinite()) value.coerceIn(minimum, 1f) else 0f

    companion object {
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
            PhotoControl.nativeControls.map { it.safe(source[it.key] ?: 0f) }
        )
        val Neutral = from(emptyMap())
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
