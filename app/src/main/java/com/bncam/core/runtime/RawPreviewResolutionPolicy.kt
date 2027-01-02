package com.bncam.core.runtime

/** Display only. Capture geometry is chosen independently for each sensor and format. */
enum class RawStreamPriority(val label: String) {
    RESOLUTION("Maximum resolution"),
    FPS("Maximum FPS");

    companion object {
        val DEFAULT = FPS
        fun parse(stored: String?) = entries.firstOrNull { it.name == stored } ?: DEFAULT
    }
}

enum class RawPreviewQualityTier(val maxWidth: Int, val maxHeight: Int) {
    NATIVE(Int.MAX_VALUE, Int.MAX_VALUE),
    BALANCED(1440,1080),
    SHARP(2048,1536)
}

object RawPreviewResolutionPolicy {
    const val QUALITY_MAX_WIDTH = Int.MAX_VALUE
    const val QUALITY_MAX_HEIGHT = Int.MAX_VALUE
    const val SHARP_PROTOTYPE_MAX_WIDTH = 2048
    const val SHARP_PROTOTYPE_MAX_HEIGHT = 1536

    fun tier(priority: RawStreamPriority) = if (priority == RawStreamPriority.FPS)
        RawPreviewQualityTier.BALANCED else RawPreviewQualityTier.NATIVE

    fun cfaCellDecimation(cropWidth: Int, cropHeight: Int,
                          tier: RawPreviewQualityTier = RawPreviewQualityTier.NATIVE): Int =
        1 + maxOf((cropWidth.coerceAtLeast(2)-1)/tier.maxWidth,
                  (cropHeight.coerceAtLeast(2)-1)/tier.maxHeight)

    fun outputDimensions(cropWidth: Int, cropHeight: Int,
                         tier: RawPreviewQualityTier = RawPreviewQualityTier.NATIVE): Pair<Int, Int> {
        val w = cropWidth.coerceAtLeast(2) and -2
        val h = cropHeight.coerceAtLeast(2) and -2
        val d = cfaCellDecimation(w,h,tier)
        return ((w/d and -2).coerceAtLeast(2)) to ((h/d and -2).coerceAtLeast(2))
    }

    /** Keep optional analysis small even when rendering the full sensor. */
    fun analysisStride(w: Int,h: Int) = when {
        maxOf(w,h) > 8192 -> 32
        maxOf(w,h) > 4096 -> 16
        maxOf(w,h) > 2048 -> 8
        else -> 4
    }

    fun sharpPrototypeDimensions(cropWidth: Int, cropHeight: Int) =
        outputDimensions(cropWidth,cropHeight,RawPreviewQualityTier.SHARP)
}
