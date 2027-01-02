package com.bncam.core.quality

import com.bncam.data.settings.*
import org.junit.Assert.*
import org.junit.Test

class RawColorHistoryTest {
    @Test fun toneSetpointKeepsStoredAndPortableStrengths() {
        val tone = PhotoControl.TONE
        assertEquals(-1f, tone.minimum, 0f)
        assertEquals(0f, tone.strengthAt(-1f), 0f)
        assertEquals(1f, tone.strengthAt(0f), 0f)
        assertEquals(1.15f, tone.strengthAt(1f), 0f)
        assertEquals(1f, PhotographicProfile.from(emptyMap()).transport()[tone.ordinal], 0f)
        assertEquals(0f, PhotographicProfile.Neutral.transport()[tone.ordinal], 0f)
        assertEquals(1f, LibpatcherProfileResolver.byKey.getValue(tone.key).portableDefault!!.toFloat(), 0f)
        for (n in -100..100) {
            val position = n/100f
            val stored = tone.strengthAt(position)
            val snapshot = ProfilePreferences.sanitize(ProfileSettingsSnapshot(floatValues=mapOf(tone.key to stored)))
            val profile = LibpatcherProfileResolver.photographic("1_profile_1",snapshot)
            assertEquals(stored,profile.transport()[tone.ordinal],0f)
            assertEquals(position,tone.sliderValue(profile.parameters().getValue(tone.key)),1e-6f)
            assertEquals(PhotographicProfile.Neutral,LibpatcherProfileResolver.photographic("disabled",snapshot))
        }
    }

    private val t = RawColorHistory.Frame("wide", 5, 800000000L, 320, 10000000L)
    private val m = floatArrayOf(1.2f,-.2f,0f,0f,1f,0f,0f,-.1f,1.1f)
    private val indoor = floatArrayOf(1.42321f, 1f, 1f, 2.51388f)
    private val daylight = floatArrayOf(1.96422f, 1f, 1f, 1.97471f)
    private val history = RawColorHistory().apply { observe(t, indoor, m, true) }

    @Test fun identicalShotsWithIntermittentMetadata() {
        for (i in 0..6) {
            val frame = t.copy(timestamp=t.timestamp+i*33000000L)
            val gains = if (i%2==0) indoor else null
            val matrix = if (i%3==0) m else null
            val result = history.recent(frame, gains, matrix)
            assertTrue(result.paired)
            assertArrayEquals(indoor, result.gains, 0f)
            assertArrayEquals(m, result.matrix, 0f)
        }
    }

    @Test fun changingLightAndLateResultsDoNotRewriteShutterSnapshot() {
        val snapshot = history.snapshot("wide",5)!!
        val next = t.copy(timestamp=850000000L)
        val before = history.recent(next,daylight,null)
        assertEquals("CAMERA2_GAINS", before.owner)
        assertNull(before.matrix)
        history.observe(next,daylight,m,true)
        history.observe(t,indoor,m,true)
        assertArrayEquals(indoor,RawColorHistory.resolve(next,null,null,snapshot.pairs).gains,0f)
        assertArrayEquals(daylight,history.recent(next,null,null).gains,0f)
        assertEquals("CAMERA2_EXACT",history.recent(next,daylight,m).owner)
        assertArrayEquals(daylight,history.recent(next,daylight,m).gains,0f)
    }

    @Test fun rejectMismatchedFrames() {
        for (bad in listOf(t.copy(sensor="tele"),t.copy(generation=6),t.copy(timestamp=799999999L),
            t.copy(timestamp=1050000001L),t.copy(iso=640),t.copy(exposureNs=1),
            t.copy(iso=0),t.copy(flash=true))) {
            assertFalse(history.recent(bad,null,null).paired)
        }
        assertNull(history.snapshot("wide",5)!!.forAnchor(6,t.timestamp))
        history.observe(t.copy(sensor="tele",generation=6),daylight,m,true)
        assertNull(history.snapshot("wide",5))
        assertFalse(history.recent(t,null,null).paired)
    }

    @Test fun incompleteFrameCannotOwnAMatrix() {
        val noGains = RawColorHistory.resolve(t, null, m, emptyList())
        assertNull(noGains.matrix)
        assertFalse(noGains.paired)
        assertNull(RawColorHistory.resolve(t.copy(sensor=""), indoor, m, emptyList()).matrix)
        assertNull(RawColorHistory.resolve(t.copy(timestamp=0L), indoor, m, emptyList()).matrix)
        val recovered = history.recent(t.copy(timestamp=t.timestamp + 1), null, m)
        assertEquals("CAMERA2_RECENT", recovered.owner)
        assertArrayEquals(indoor, recovered.gains, 0f)
        assertArrayEquals(m, recovered.matrix, 0f)
    }

    @Test fun rejectInvalidObservations() {
        val h = RawColorHistory()
        h.observe(t,indoor,FloatArray(9),true)
        h.observe(t,FloatArray(4) { Float.NaN },m,true)
        h.observe(t,indoor,m,false)
        assertEquals("SCENE_FALLBACK", h.recent(t,null,null).owner)
    }

    @Test fun presetUsesRawGainsExactlyOnce() {
        val settings = LensAwbCalibrationSettings(mode=LensAwbCalibrationModes.BNCAM_PRESET, presetId=1)
        val calibration = ResolvedAwbCalibration(true,"preset",emptyList(),null,"fixture")
        fun apply(g: FloatArray) = AwbCalibrationEngine.applyToCamera2Prior(g,calibration,settings,0)!!.gains
        val preview = apply(history.recent(t,indoor,m).gains!!)
        val capture = apply(history.recent(t.copy(timestamp=810000000L),null,null).gains!!)
        assertArrayEquals(preview,capture,0f)
        assertArrayEquals(indoor,history.recent(t,null,null).gains,0f)
        assertTrue(AwbCalibrationEngine.hasExplicitDevelopedAuthority(settings))
    }

    @Test fun photographicProfileRoundTripAndBounds() {
        for (wp in listOf(-1f,-.5f,0f,.2f,.39f,.6f,1f,Float.NaN,2f)) {
            val values = ProfileSettingsSnapshot(floatValues=mapOf(PhotoControl.WHITE_POINT.key to wp))
            val plan = LibpatcherProfileResolver.photographic("profile1", values)
            assertEquals(PhotoControl.WHITE_POINT.safe(wp),plan.transport()[4],0f)
            assertEquals(plan,PhotographicProfile.from(plan.parameters()))
            assertEquals(0f,PhotographicProfile.Neutral.whitePoint,0f)
        }
    }

    @Test fun livePlanSurvivesLateBuildAndSwitches() {
        val state = PreviewPhotoState()
        val zero = PhotographicProfile.Neutral
        val plus = PhotographicProfile.from(mapOf(PhotoControl.WHITE_POINT.key to .39f))
        val minus = PhotographicProfile.from(mapOf(PhotoControl.WHITE_POINT.key to -.5f))
        state.bind("A",1)
        assertTrue(state.update("A",1,plus))
        assertEquals(plus,state.resolve("A",zero))
        assertTrue(state.update("A",1,minus))
        assertEquals(minus,state.resolve("A",plus))
        state.bind("B",2)
        assertFalse(state.update("A",1,zero))
        assertEquals(plus,state.resolve("B",plus))
        state.bind("A",3)
        assertFalse(state.update("A",1,plus))
        assertEquals(minus,state.resolve("A",minus))
        assertTrue(state.update("A",3,zero))
        assertEquals(zero,state.resolve("A",minus))
    }

    @Test fun missingMetadataCanRenderButMustNotBecomeCaptureEvidence() {
        val h = RawColorHistory()
        h.observe(t, null, null, false)
        repeat(90) { i ->
            val frame = t.copy(timestamp = t.timestamp + i * 33_000_000L, iso = 0, exposureNs = 0L)
            val camera = h.recent(frame, null, null)
            val display = h.forDisplay(camera, indoor, m, null, null, false)
            assertEquals("DISPLAY_CONFIG", display.owner)
            assertArrayEquals(indoor, display.gains, 0f)
            assertArrayEquals(m, display.matrix, 0f)
            assertFalse(display.paired)
            assertEquals(0L, display.timestamp)
            assertNull(camera.gains)
        }
        assertTrue(h.snapshot(t.sensor, t.generation)!!.pairs.isEmpty())
        val exact = h.recent(t, daylight, m)
        assertSame(exact, h.forDisplay(exact, indoor, m, null, null, true))
    }

    @Test fun incompletePairUsesStaticCharacterizationOrTheWholeValidatedConfig() {
        val partial = RawColorHistory.resolve(t, daylight, null, emptyList())
        val fromSensor = history.forDisplay(partial, indoor, m, m, null, true)
        assertArrayEquals(daylight, fromSensor.gains, 0f)
        assertSame(m, fromSensor.matrix)
        val configured = history.forDisplay(partial, indoor, m, null, null, true)
        assertArrayEquals(indoor, configured.gains, 0f)
        assertFalse(configured.exactGains)
    }
}
