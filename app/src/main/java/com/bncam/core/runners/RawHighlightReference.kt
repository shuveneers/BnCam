package com.bncam.core.runners

import android.graphics.ImageFormat

/** Logging only. A fused master, a pilot estimate or a scaled RAW10 publication
 * cannot be used to score the estimator against the native single exposure. */
internal fun highlightReference(
    key: RawFrameDomain, dng: Map<String,String>, isp: Map<String,String>
): Pair<String,Double>? {
    val view = key.analysis?.view ?: return null
    if (key.format != ImageFormat.RAW_SENSOR || key.geometry.size < 6 ||
        dng["framesUsedForDng"] != "1" || dng["singleFrameAnchorPayloadPreserved"] !in listOf("1","true") ||
        dng["payloadWhiteLevel"]?.toIntOrNull() != key.white ||
        view.w % 2 != 0 || view.h % 2 != 0) return null
    val (width,height,left,top,w) = key.geometry
    val h = key.geometry[5]
    if (view != RawBox(left,top,w,h) || w <= 0 || h <= 0) return null
    val dw = dng["width"]?.toIntOrNull()
    val dh = dng["height"]?.toIntOrNull()
    val cropInMaster = when {
        dw == width && dh == height -> view
        dw == w && dh == h -> RawBox(0,0,w,h)
        else -> return null
    }
    val complete = dw == w && dh == h && cropInMaster.x == 0 && cropInMaster.y == 0
    val (source,value) = when {
        complete && dng["raw16FullStatsSource"] == "FULL_FRAME_CPU_EXACT" ->
            "RAW16_CPU" to dng["fullRaw16SaturatedCount"]
        isp["rawPublicationTimestampNs"]?.toLongOrNull() == key.timestamp && key.timestamp > 0 &&
            isp["rawWorkingLeft"]?.toIntOrNull() == cropInMaster.x &&
            isp["rawWorkingTop"]?.toIntOrNull() == cropInMaster.y &&
            isp["rawWorkingWidth"]?.toIntOrNull() == w &&
            isp["rawWorkingHeight"]?.toIntOrNull() == h &&
            isp["rawPublicationWhite"]?.toDoubleOrNull() == key.white.toDouble() ->
            "RAW16_NORMALIZE_PRE_DEFECT" to isp["rawOriginalAtPayloadWhite"]
        else -> return null
    }
    val total = w.toLong()*h
    val count = value?.toLongOrNull()?.takeIf { it in 0..total } ?: return null
    return source to count.toDouble()/total
}
