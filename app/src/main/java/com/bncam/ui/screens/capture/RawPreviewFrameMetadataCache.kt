package com.bncam.ui.screens.capture

/** Preview-only Camera2 metadata. Capture keeps its independent ring/metadata ownership. */
internal class RawPreviewFrameMetadataCache(
    private val capacity: Int = 24,
    private val maxAgeNs: Long = 1_000_000_000L
) {
    data class Key(val generation: Int, val sensorId: String, val source: ViewfinderEffectiveSource,
                   val timestampNs: Long)

    data class Entry(
        val black: FloatArray?, val white: Int?,
        val lensMap: FloatArray? = null, val lensColumns: Int = 0, val lensRows: Int = 0,
        val postRawBoost: Int? = null,
        val exposureNs: Long? = null, val iso: Int? = null,
        val previewRatio: Float = 1f
    ) {
        fun snapshot() = copy(black = black?.copyOf(), lensMap = lensMap?.copyOf())
    }

    data class Match(val exact: Entry?, val trustedBlack: FloatArray?) {
        // Match IspCore's [50,800] metadata range and unity display floor.
        fun displayGain(fallback: Float): Float {
            val boost = exact?.postRawBoost?.takeIf { it > 0 }
                ?.let { it.coerceIn(100,800)/100f } ?: fallback.coerceIn(1f,8f)
            return (boost*(exact?.previewRatio ?: 1f)).coerceIn(1f,8f)
        }
    }

    private data class Stored(val entry: Entry, val arrivedNs: Long)
    private val entries = LinkedHashMap<Key, Stored>()

    @Synchronized fun record(key: Key, entry: Entry, nowNs: Long) {
        if (key.timestampNs <= 0L || key.sensorId.isBlank()) return
        expire(nowNs)
        entries[key] = Stored(entry.snapshot(), nowNs)
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }

    @Synchronized fun hasExact(key: Key, nowNs: Long): Boolean {
        expire(nowNs)
        return entries.containsKey(key)
    }

    @Synchronized fun match(key: Key, nowNs: Long): Match {
        expire(nowNs)
        val exact = entries[key]?.entry?.snapshot()
        val trusted = entries.entries.asSequence()
            .filter { (candidate, stored) ->
                candidate.generation == key.generation && candidate.sensorId == key.sensorId &&
                    candidate.source == key.source && candidate.timestampNs <= key.timestampNs &&
                    key.timestampNs - candidate.timestampNs <= maxAgeNs && stored.entry.black != null
            }
            .maxByOrNull { it.key.timestampNs }?.value?.entry?.black?.copyOf()
        return Match(exact, trusted)
    }

    @Synchronized fun discard(key: Key) { entries.remove(key) }
    @Synchronized fun clear() { entries.clear() }
    @Synchronized fun size(): Int = entries.size

    private fun expire(nowNs: Long) {
        entries.entries.removeAll { nowNs - it.value.arrivedNs > maxAgeNs }
    }
}
