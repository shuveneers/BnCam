package com.bncam.test

import java.io.File

/** Source contracts for boundaries that require a device to execute.
 * Resolve both supported test working directories and normalize checkout line endings. */
internal object ProductionSource {
    private val app = sequenceOf(File("."), File("app"))
        .first { File(it, "src/main/cpp/IspCore.cpp").isFile }
    private fun read(relative: String) = File(app, "src/main/$relative").readText().replace("\r\n", "\n")
    fun kotlin(path: String) = read("java/com/bncam/$path.kt")
    fun native(path: String) = read("cpp/$path")
}
