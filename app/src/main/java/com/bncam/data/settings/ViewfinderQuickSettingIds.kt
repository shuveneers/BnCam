package com.bncam.data.settings

/** Persistent identifiers shared by the picker, camera overlay and DataStore. */
internal object ViewfinderQuickSettingIds {
    const val AE_CONTROL = "ae_control"
    const val FLASH = "flash"
    const val TIMER = "timer"
    const val WATERMARK = "watermark"
    const val OUTPUT = "output"
    const val VIEWFINDER = "viewfinder"
    const val GEOTAG = "geotag"
    const val FOCUS_PEAKING = "focus_peaking"
    const val METERING = "metering"
    const val HISTOGRAM = "histogram"
    const val FOCUS_TRACK = "focus_track"
    const val HORIZON_LEVELER = "horizon_leveler"
    const val FACE_DETECTION = "face_detection"

    const val DEBUG = "debug"
    const val RAW_PRIORITY = "raw_priority"
    const val GRID = "grid_lines"
    const val CROSSHAIR = "center_crosshair"
    const val FOCUS_DATA = "focus_data"
    const val MAX_BRIGHTNESS = "max_brightness"
    const val SOUNDS = "camera_sounds"
    const val HAPTICS = "haptics"

    val defaults = listOf(
        FLASH, TIMER, DEBUG,
        OUTPUT, VIEWFINDER, AE_CONTROL,
        METERING, HISTOGRAM, FOCUS_PEAKING
    )
    val all = defaults + listOf(
        WATERMARK, GEOTAG, FOCUS_TRACK,
        HORIZON_LEVELER, FACE_DETECTION, RAW_PRIORITY,
        GRID, CROSSHAIR, FOCUS_DATA,
        MAX_BRIGHTNESS, SOUNDS, HAPTICS
    )

    fun resolve(ids: List<String>): List<String> =
        (ids.map { it.trim() }.filter { it in all } + defaults).distinct().take(defaults.size)

    fun assign(ids: List<String>, slot: Int, id: String): List<String> {
        val result = resolve(ids).toMutableList()
        if (slot !in result.indices || id !in all) return result
        val other = result.indexOf(id)
        if (other >= 0) result[other] = result[slot]
        result[slot] = id
        return result
    }
}
