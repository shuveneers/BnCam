package com.bncam.core.isp.raw

/** Snapshot independent of JNI lifetime. Indices refer to the suffix passed to native. */
internal data class RawMasterLineage(
    val capture: String,
    val id: String,
    val anchor: String,
    val inputs: List<Long>,
    val contributingSupports: List<Long>,
    val contributing: Int?,
    val hdr: Boolean,
    val domain: String,
    val bytes: Int = 0
) {
    fun comparison(dng: RawMasterLineage?): String = when {
        dng == null || capture != dng.capture -> "NOT_COMPARABLE"
        id == dng.id -> "SAME_NATIVE_MASTER"
        anchor != dng.anchor -> "DIFFERENT_ANCHOR"
        hdr || dng.hdr -> "HDR_PROCESSING_MASTER"
        domain != dng.domain -> "NOT_COMPARABLE"
        contributing == null || dng.contributing == null -> "UNKNOWN"
        inputs.size != dng.inputs.size || contributing != dng.contributing -> "DIFFERENT_FRAME_COUNT"
        inputs != dng.inputs || contributingSupports != dng.contributingSupports -> "DIFFERENT_SUPPORT_SET"
        else -> "INDEPENDENT_MASTER"
    }
}

internal fun contributingIndices(stats: Map<String, String>, available: Int): Set<Int> {
    val n = stats["rawFramesSelected"]?.toIntOrNull()?.takeIf { it in 1..available } ?: return emptySet()
    return stats["rawContributingSupportIndices"].orEmpty().split(',').mapNotNull { item ->
        item.toIntOrNull()?.takeIf { it in 0 until n - 1 }?.let { available - n + it }
    }.toSet()
}
