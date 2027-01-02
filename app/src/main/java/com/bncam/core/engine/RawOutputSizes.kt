package com.bncam.core.engine

import android.hardware.camera2.params.StreamConfigurationMap
import android.util.Size

/** Include slow high-resolution outputs belonging to this same Camera2 pixel mode. */
internal fun StreamConfigurationMap?.rawSizes(format: Int): List<Size> = captureSizes(format)

internal fun StreamConfigurationMap?.captureSizes(format: Int): List<Size> {
    val map = this ?: return emptyList()
    val normal = map.getOutputSizes(format)?.toList().orEmpty()
    val high = runCatching { map.getHighResolutionOutputSizes(format)?.toList().orEmpty() }
        .getOrDefault(emptyList())
    return (normal + high).distinct()
}
