package com.bncam.ui.screens.capture

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PostPhase10ModeStripContractTest {
    private val appDir = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
        .firstOrNull { File(it, "src/main/java/com/bncam/ui/screens/capture/CameraScreen.kt").isFile }
        ?: error("Unable to locate app module")

    private fun read(path: String) = File(appDir, path).readText()

    @Test
    fun photoAndVideoUseTheStripAndShotModesRemainSelectable() {
        val camera = read("src/main/java/com/bncam/ui/screens/capture/CameraScreen.kt")
        val photo = camera.indexOf("onModeSelected(ViewfinderMode.PHOTO)")
        val video = camera.indexOf("onModeSelected(ViewfinderMode.VIDEO)")
        assertTrue(photo >= 0 && video > photo)
        assertTrue(camera.contains("else ViewfinderMode.PORTRAIT"))
        assertTrue(camera.contains("else ViewfinderMode.NIGHT"))
    }

    @Test
    fun `fresh camera host starts Photo without persistent mode storage`() {
        val camera = read("src/main/java/com/bncam/ui/screens/capture/CameraScreen.kt")
        val mode = read("src/main/java/com/bncam/core/capture/ViewfinderMode.kt")
        assertTrue("mutableStateOf(ViewfinderMode.PHOTO)" in camera)
        assertTrue("NIGHT(\"Night\")" in mode)
        assertTrue("PHOTO(\"Photo\")" in mode)
        assertTrue("PORTRAIT(\"Portrait\")" in mode)
        assertTrue("VIDEO(\"Video\")" in mode)
    }

}
