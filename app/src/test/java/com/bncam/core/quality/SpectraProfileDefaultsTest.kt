package com.bncam.core.quality

import android.graphics.ImageFormat
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.bncam.core.engine.CaptureStrategy
import com.bncam.data.settings.ProfileIspKeys
import com.bncam.data.settings.ProfilePreferences
import com.bncam.data.settings.ProfileSettingsSnapshot
import org.junit.Assert.*
import org.junit.Test

class SpectraProfileDefaultsTest {
    private val zero = SpectraProfileCharacterValues(0f,0f,0f,0f)

    @Test fun defaultsAreZeroInProfileRuntimeAndPortableSettings() {
        assertFalse(SpectraProfileDefaults.ENABLED)
        assertEquals(zero,SpectraProfileDefaults.values())
        assertEquals("Base",SpectraProfileCharacters.infer(zero))
        val runtime = ProfileNoiseTuning(spectraEnabled = true)
        assertArrayEquals(zero.array(),floatArrayOf(runtime.spectraLuma,runtime.spectraChroma,
            runtime.spectraDetailProtection,runtime.spectraLowFrequency),0f)
        for (key in listOf(ProfileIspKeys.SPECTRA_LUMA,ProfileIspKeys.SPECTRA_CHROMA,
            ProfileIspKeys.SPECTRA_DETAIL,ProfileIspKeys.SPECTRA_LOW_FREQUENCY)) {
            assertEquals(0f,LibpatcherProfileResolver.byKey.getValue(key).portableDefault!!.toFloat(),0f)
        }
        assertEquals(1f,SpectraProfileDefaults.MASTER_AUTHORITY,0f)
        assertEquals(1f,SpectraProfileDefaults.ADAPTIVE_RESPONSE,0f)
    }

    @Test fun everyExplicitEnableReturnsToZeroWhileReopeningDoesNotResetValues() {
        for (choice in SpectraProfileCharacters.choices) {
            val state = SpectraProfileState(true,choice.values)
            assertSame(state,state.toggle(true))
            val off = state.toggle(false)
            assertFalse(off.enabled)
            assertEquals(choice.values,off.values)
            assertEquals(SpectraProfileState(true,zero),off.toggle(true))
        }
    }

    @Test fun savedControlsReachBothRawRoutesAndRemainInactiveForYuv() {
        val prefs = mutablePreferencesOf()
        val id = "lens_profile_1"
        val keys = listOf(ProfileIspKeys.SPECTRA_LUMA, ProfileIspKeys.SPECTRA_CHROMA,
            ProfileIspKeys.SPECTRA_DETAIL, ProfileIspKeys.SPECTRA_LOW_FREQUENCY)
        val catalog = LibpatcherProfileResolver
        val legacy = SpectraProfileCharacterValues(.55f,.85f,.25f,.80f)
        for (v in SpectraProfileCharacters.choices.map { it.values } + legacy) {
            val p = ProfileSettingsSnapshot(intValues = mapOf(ProfileIspKeys.SPECTRA_ENABLED to 1),
                floatValues = keys.zip(v.array().toList()).toMap())
            ProfilePreferences.replace(prefs,id,p)
            val snapshot = ProfilePreferences.read(prefs,id,catalog.renderSpecs,false)
            for (mode in CaptureStrategy.entries) {
                for (format in listOf(ImageFormat.RAW10,ImageFormat.RAW_SENSOR,ImageFormat.YUV_420_888)) {
                    val actual = catalog.resolve(snapshot,id,format,mode,ViewfinderLiveTuningSnapshot(),false).noiseTuning
                    assertEquals(format != ImageFormat.YUV_420_888,actual.spectraEnabled)
                    assertArrayEquals(v.array(),floatArrayOf(actual.spectraLuma,actual.spectraChroma,
                        actual.spectraDetailProtection,actual.spectraLowFrequency),0f)
                }
            }
        }
        ProfilePreferences.replace(prefs,id,ProfileSettingsSnapshot())
        val reset = ProfilePreferences.read(prefs,id,catalog.renderSpecs,true)
        assertEquals(0,reset.intValues[ProfileIspKeys.SPECTRA_ENABLED])
        keys.forEach { assertEquals(0f,reset.floatValues.getValue(it),0f) }
    }

    @Test fun naturalStaysCompatibleAndOtherPresetsHaveDistinctPurposes() {
        assertEquals(listOf("Base","Natural","Detail","Night"),SpectraProfileCharacters.names)
        val natural = SpectraProfileCharacters.natural.values
        assertEquals(SpectraProfileCharacterValues(.2f,.6f,.35f,.6f),natural)
        val detail = SpectraProfileCharacters.detail.values
        val night = SpectraProfileCharacters.night.values
        assertTrue(detail.luma < natural.luma && detail.detailProtection > natural.detailProtection)
        assertTrue(night.chroma > natural.chroma && night.lowFrequency > natural.lowFrequency)
        assertTrue(night.luma < night.chroma)
        assertEquals("Custom",SpectraProfileCharacters.infer(natural.copy(chroma = .61f)))
        for (choice in SpectraProfileCharacters.choices) {
            assertTrue(choice.values.array().all { it in -1f..1f })
            assertEquals(choice.name,SpectraProfileCharacters.infer(choice.values))
        }
    }
}
