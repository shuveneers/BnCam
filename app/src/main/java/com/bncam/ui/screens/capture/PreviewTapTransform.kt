package com.bncam.ui.screens.capture

import com.bncam.core.capture.NormalizedPoint

/** Inverse of the GL triangle strip, in top-left visible image coordinates. */
internal class PreviewTapTransform(
    private val quad: FloatArray, private val uv: FloatArray, private val matrix: FloatArray?
) {
    fun matches(vertices: FloatArray, coords: FloatArray, st: FloatArray?) =
        quad.contentEquals(vertices) && uv.contentEquals(coords) && matrix.contentEquals(st)

    fun map(x: Float, y: Float, mirrored: Boolean): NormalizedPoint? {
        val s = ((if (mirrored) 1-x else x)*2-1-quad[0])/(quad[2]-quad[0])
        val t = (1-2*y-quad[1])/(quad[5]-quad[1])
        if (s !in 0f..1f || t !in 0f..1f) return null
        val u = uv[0]+s*(uv[2]-uv[0])+t*(uv[4]-uv[0])
        val v = uv[1]+s*(uv[3]-uv[1])+t*(uv[5]-uv[1])
        val m = matrix
        if (m != null) return NormalizedPoint(m[0]*u+m[4]*v+m[12],m[1]*u+m[5]*v+m[13]).bounded()
        val span = uv.maxOrNull()!! - uv.minOrNull()!!
        if (span <= 0f) return null
        return NormalizedPoint(.5f+(u-.5f)/span,.5f+(v-.5f)/span).bounded()
    }
}
