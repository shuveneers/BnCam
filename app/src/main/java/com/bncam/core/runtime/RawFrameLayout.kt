package com.bncam.core.runtime

/** Stride includes padding, but the last row need only contain the live samples. */
data class RawFrameLayout(
    val width: Int, val height: Int, val packed10: Boolean,
    val row: Int, val pixel: Int, val position: Int, val limit: Int, val capacity: Int
) {
    fun matches(expectedWidth: Int, expectedHeight: Int): Boolean {
        if (width != expectedWidth || height != expectedHeight || width < 2 || height < 2 ||
            position < 0 || limit < position || capacity < limit) return false
        if (packed10 && (width % 4 != 0 || height % 2 != 0 || pixel != 0)) return false
        if (!packed10 && pixel != 2) return false
        val live = if (packed10) width.toLong() / 4 * 5 else width * 2L
        return row >= live && row.toLong() * (height - 1) + live <= limit.toLong() - position
    }
}

/** Bound to the leased image, so a lens switch cannot change capture geometry. */
data class RawFrameGeometry(
    val sensor: String, val generation: Int, val timestampNs: Long,
    val stream: CaptureRawGeometry, val layout: RawFrameLayout,
    val left: Int, val top: Int, val right: Int, val bottom: Int
) {
    fun accepts(w: Int, h: Int, fmt: Int, epoch: Int, timestamp: Long) =
        epoch == generation && timestamp == timestampNs && fmt == stream.format &&
            w == stream.bufferWidth && h == stream.bufferHeight && layout.matches(w,h) &&
            left <= stream.cropLeft && top <= stream.cropTop &&
            right >= stream.cropLeft + stream.cropWidth && bottom >= stream.cropTop + stream.cropHeight
}
