package com.bncam.core.capture

import kotlin.math.log2

/** Physical result tuples only. No Camera2 objects, frame leases or per-frame text. */
internal class ExposureResultHistory {
    private val slots = Array(48) { LongArray(13) }
    private var generation = -1
    private var sensor = ""
    private var end = 0
    private var count = 0

    @Synchronized fun record(session: Int, id: String, revision: Long, epoch: Long, submitted: Long,
        received: Long, timestamp: Long, time: Long, iso: Int, mode: Int?, state: Int?, lock: Boolean?,
        compensation: Int?, requestedTime: Long?, requestedIso: Int?) {
        if (timestamp <= 0 || time <= 0 || iso <= 0 || session < generation) return
        if (generation != session || sensor != id) {
            generation = session
            sensor = id
            count = 0
        }
        val s = slots[end]
        s[0] = timestamp
        s[1] = time
        s[2] = iso.toLong()
        s[3] = revision
        s[4] = epoch
        s[5] = submitted
        s[6] = received
        s[7] = mode?.toLong() ?: -1
        s[8] = state?.toLong() ?: -1
        s[9] = when (lock) { null -> -1L; true -> 1L; false -> 0L }
        s[10] = compensation?.toLong() ?: Long.MIN_VALUE
        s[11] = requestedTime ?: 0L
        s[12] = requestedIso?.toLong() ?: 0L
        end = (end + 1) % slots.size
        count = minOf(count+1, slots.size)
    }

    @Synchronized fun snapshot(session: Int, id: String, preview: Long?, selected: Long?,
        selectedTime: Long?, selectedIso: Int?): String {
        if (session != generation || id != sensor || count == 0) return "no_matching_results"
        return buildString {
            append("sensor=$id,generation=$session,rendered=$preview,selected=$selected")
            append(",fields=ts/ns/iso/rev/epoch/submit/receive/ae/state/lock/evIndex/reqNs/reqIso")
            var rendered = 0.0
            var previous = 0.0
            var latest = 0.0
            for (i in count downTo 1) {
                val s = slots[(end + slots.size - i) % slots.size]
                previous = latest
                latest = s[1].toDouble() * s[2]
                if (s[0] == preview) rendered = latest
                if (i <= 8 || i % 6 == 0 || s[0] == preview || s[0] == selected) {
                    append('|')
                    for (j in s.indices) {
                        if (j > 0) append('/')
                        if (s[j] == Long.MIN_VALUE) append('?') else append(s[j])
                    }
                }
            }
            if (previous > 0) append(",lastResultDeltaEv=${log2(latest/previous)}")
            val delta = if (rendered > 0 && selectedTime != null && selectedTime > 0 &&
                selectedIso != null && selectedIso > 0) log2(selectedTime.toDouble()*selectedIso/rendered) else null
            append(",selectedMinusRenderedEv=$delta")
        }
    }
}
