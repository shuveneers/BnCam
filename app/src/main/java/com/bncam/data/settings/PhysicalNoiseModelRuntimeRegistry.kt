package com.bncam.data.settings

import android.content.Context
import com.bncam.BnCamProcessContext
import com.bncam.core.quality.NoiseModelCfaPattern
import com.bncam.core.quality.NoiseModelSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap

/**
 * Capture-safe bridge from DataStore to the non-suspending shutter-time snapshot constructor.
 * Settings are cached by stable lens key. UI writes invalidate the relevant cache entry; preset
 * catalog mutations invalidate all entries because any lens can select a global user preset.
 */
object PhysicalNoiseModelRuntimeRegistry {
    private data class CachedSettings(
        val settings: LensPhysicalNoiseModelSettings,
        val userPresets: List<NoiseModelPreset>
    )

    private val cache = ConcurrentHashMap<String, CachedSettings>()

    fun initialize(context: Context) {
        BnCamProcessContext.initialize(context)
    }

    fun invalidate(lensId: String) {
        cache.remove(SettingsRepository.safeLensKeyPart(lensId))
    }

    fun invalidateAll() {
        cache.clear()
    }

    // Never block the metering thread on DataStore. First frames use Camera2 while warming.
    private val warming = ConcurrentHashMap.newKeySet<String>()
    private val io = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
    fun exposureModel(lensId: String): ((Int) -> DoubleArray?)? {
        val key = SettingsRepository.safeLensKeyPart(lensId)
        val loaded = cache[key]
        if (loaded == null) {
            val context = BnCamProcessContext.getOrNull() ?: return null
            if (warming.add(key)) io.launch {
                try { loadBlocking(context, lensId)?.let { cache.putIfAbsent(key, it) } }
                finally { warming.remove(key) }
            }
            return null
        }
        val s = loaded.settings.sanitized()
        val model = when (s.source) {
            NoiseModelSource.SYSTEM -> s.systemModel
            NoiseModelSource.MANUAL -> s.manualModel
            NoiseModelSource.PRESET -> s.selectedPresetId?.let { NoiseModelPresetCatalog.resolve(it, loaded.userPresets)?.model }
            else -> null
        } ?: return null
        val core = runCatching { model.toCoreModel() }.getOrNull() ?: return null
        val a = core.a
        val b = core.b
        val c = core.c
        val d = core.d
        val so = DoubleArray(8)
        return model@{ iso ->
            val x = runCatching { com.bncam.core.quality.NoiseModelResolver.resolveParametricIso(
                iso, s.dynamicIsoEnabled, s.dynamicIsoCoefficient) }.getOrNull() ?: return@model null
            val digital = maxOf(1.0, x / core.isoStep)
            for (k in 0..3) {
                val shot = a[k]*x + b[k]
                val read = c[k]*x*x + d[k]*digital*digital
                if (!shot.isFinite() || !read.isFinite() || shot <= 0 || read < 0) return@model null
                so[k*2] = shot
                so[k*2+1] = read
            }
            so
        }
    }

    // Shutter comparisons may use an already loaded per-lens policy. Never perform
    // synchronous I/O for optional quality evidence. OEM remains exact per exposure.
    internal fun forSelection(lensId: String, iso: Int, pattern: NoiseModelCfaPattern,
                              cameraS: DoubleArray, cameraO: DoubleArray) =
        cache[SettingsRepository.safeLensKeyPart(lensId)]?.let {
            PhysicalNoiseModelCaptureResolver.resolve(lensId, iso, pattern, cameraS, cameraO,
                it.settings, it.userPresets).resolved
        }

    fun resolve(
        lensId: String,
        captureIso: Int,
        cfaName: String,
        cameraS: DoubleArray,
        cameraO: DoubleArray
    ): PhysicalNoiseModelCaptureResolution? {
        val cfaPattern = runCatching { NoiseModelCfaPattern.fromName(cfaName) }.getOrNull()
            ?: return null
        val stableLensKey = SettingsRepository.safeLensKeyPart(lensId)
        val context = BnCamProcessContext.getOrNull()
        val cached = cache[stableLensKey]
        val loaded = cached ?: context?.let { loadBlocking(it, lensId) }?.also {
            cache[stableLensKey] = it
        }

        // If process context is not ready, preserve physical continuity with OEM rather than using
        // a stale legacy Manual/Off path. This state is transient during process startup only.
        if (loaded == null) {
            val fallbackSettings = LensPhysicalNoiseModelSettings(source = NoiseModelSource.OEM)
            return PhysicalNoiseModelCaptureResolver.resolve(
                lensId = lensId,
                captureIso = captureIso,
                cfaPattern = cfaPattern,
                cameraS = cameraS,
                cameraO = cameraO,
                settings = fallbackSettings,
                userPresets = emptyList()
            ).copy(settingsReady = false)
        }

        return PhysicalNoiseModelCaptureResolver.resolve(
            lensId = lensId,
            captureIso = captureIso,
            cfaPattern = cfaPattern,
            cameraS = cameraS,
            cameraO = cameraO,
            settings = loaded.settings,
            userPresets = loaded.userPresets
        )
    }

    private fun loadBlocking(context: Context, lensId: String): CachedSettings? = runCatching {
        runBlocking(Dispatchers.IO) {
            val settings = PhysicalNoiseModelSettingsStore(context).get(lensId)
            val userPresets = PhysicalNoiseModelPresetStore(context).userPresetsFlow.first()
            CachedSettings(settings, userPresets)
        }
    }.getOrNull()
}
