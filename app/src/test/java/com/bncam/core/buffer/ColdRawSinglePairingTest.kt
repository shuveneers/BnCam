package com.bncam.core.buffer

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.hardware.camera2.TotalCaptureResult
import com.bncam.core.capture.*
import com.bncam.core.quality.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import sun.misc.Unsafe

/** Tests the real bounded ring/lease wait; only Android payloads and arrival events are fixtures. */
class ColdRawSinglePairingTest {
    private val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let {
        it.isAccessible = true
        it.get(null) as Unsafe
    }
    private fun ring() = FrameRingBuffer(4).also { it.activateGeneration(1) }
    private fun pair(ring: FrameRingBuffer, format: Int, timestamp: Long = 9001L, epoch: Long = 7L): ZslFramePair {
        val identity = CameraRequestIdentity(1, epoch)
        val snapshot = ControlRequestSnapshot(
            identity, ControlRequestState.create(), CameraRequestSubmissionType.ONE_SHOT,
            "COLD_RAW_SINGLE", "AUTO", "AUTO", 1000L
        )
        val pair = ZslFramePair().apply {
            this.timestamp = timestamp
            generationId = 1
            frameVersion = timestamp
            this.format = format
            controlRequestEpoch = epoch
            requestProvenance = FrameRequestProvenance(identity, snapshot, "EXACT_PROVENANCE_MATCH")
            sensorMetadataSnapshot = rawTestMetadata(timestamp)
            metadata = unsafe.allocateInstance(TotalCaptureResult::class.java) as TotalCaptureResult
            hardwareBuffer = unsafe.allocateInstance(HardwareBuffer::class.java) as HardwareBuffer
        }
        val field = FrameRingBuffer::class.java.getDeclaredField("buffer").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val entries = field.get(ring) as Array<ZslFramePair>
        entries[entries.indexOfFirst { it.timestamp == 0L }] = pair
        return pair
    }
    private fun arrived(ring: FrameRingBuffer, pair: ZslFramePair) {
        FrameRingBuffer::class.java.getDeclaredMethod(
            "publishRingEvent", FrameRingEventType::class.java, ZslFramePair::class.java, Int::class.javaPrimitiveType
        ).apply { isAccessible = true }.invoke(ring, FrameRingEventType.PAIR_COMPLETED, pair, 1)
    }

    @Test fun warmExactRawPairIsLeasedImmediately() = runBlocking {
        for (format in listOf(ImageFormat.RAW10, ImageFormat.RAW_SENSOR)) {
            val ring = ring()
            val pair = pair(ring, format)
            val lease = ring.awaitAndLeaseExactRequestFrame(9001L, 1, 7L, format)
            assertSame(pair, lease!!.pair)
            assertEquals(1, pair.pinCount)
            lease.release()
            lease.release()
            assertEquals(0, pair.pinCount)
        }
    }

    @Test fun coldRaw10AndRawSensorAcceptBothArrivalOrdersAndIgnoreDuplicates() = runBlocking {
        for (format in listOf(ImageFormat.RAW10, ImageFormat.RAW_SENSOR)) {
            for (imageFirst in listOf(true, false)) {
                val ring = ring()
                val pair = pair(ring, format)
                val result = pair.metadata
                val buffer = pair.hardwareBuffer
                if (imageFirst) pair.metadata = null else pair.hardwareBuffer = null
                val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                    ring.awaitAndLeaseExactRequestFrame(9001L, 1, 7L, format)
                }
                assertFalse(waiting.isCompleted)
                pair.metadata = result
                pair.hardwareBuffer = buffer
                arrived(ring, pair)
                arrived(ring, pair)
                val lease = waiting.await()
                assertSame(pair, lease!!.pair)
                assertEquals(1, pair.pinCount)
                arrived(ring, pair)
                assertEquals(1, pair.pinCount)
                lease.release()
                assertEquals(0, pair.pinCount)
            }
        }
    }

    @Test fun neighboringTimestampWrongEpochAndWrongFormatNeverSubstituteForStill() = runBlocking {
        val ring = ring()
        val neighbor = pair(ring, ImageFormat.RAW10, 9000L)
        assertNull(ring.awaitAndLeaseExactRequestFrame(9001L, 1, 7L, ImageFormat.RAW10, 1L))
        assertNull(ring.awaitAndLeaseExactRequestFrame(9000L, 1, 8L, ImageFormat.RAW10, 1L))
        assertNull(ring.awaitAndLeaseExactRequestFrame(9000L, 1, 7L, ImageFormat.RAW_SENSOR, 1L))
        assertEquals(0, neighbor.pinCount)
    }

    @Test fun generationSwitchAndShutdownClearWakePendingCapture() = runBlocking {
        for (switchGeneration in listOf(true, false)) {
            val ring = ring()
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                ring.awaitAndLeaseExactRequestFrame(9001L, 1, 7L, ImageFormat.RAW10, 60_000L)
            }
            if (switchGeneration) ring.activateGeneration(2) else ring.clear()
            assertNull(withTimeout(500L) { waiting.await() })
        }
    }

    @Test fun cancellationDoesNotLeaseLateFrame() = runBlocking {
        val ring = ring()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            ring.awaitAndLeaseExactRequestFrame(9001L, 1, 7L, ImageFormat.RAW_SENSOR)
        }
        waiting.cancelAndJoin()
        val late = pair(ring, ImageFormat.RAW_SENSOR)
        arrived(ring, late)
        assertTrue(waiting.isCancelled)
        assertEquals(0, late.pinCount)
    }

    @Test fun clearCannotBeHiddenByImmediatelyFollowingPairEvent() = runBlocking {
        val ring = ring()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            ring.awaitAndLeaseExactRequestFrame(9001L, 1, 7L, ImageFormat.RAW10)
        }
        ring.clear()
        val late = pair(ring, ImageFormat.RAW10)
        arrived(ring, late)
        assertNull(waiting.await())
        assertEquals(0, late.pinCount)
    }

    @Test fun staleSensorMetadataAndRetiredGenerationAreRejected() = runBlocking {
        val ring = ring()
        val pair = pair(ring, ImageFormat.RAW10)
        pair.sensorMetadataSnapshot = rawTestMetadata(8999L)
        assertNull(ring.awaitAndLeaseExactRequestFrame(9001L, 1, 7L, ImageFormat.RAW10, 1L))
        assertNull(ring.awaitAndLeaseExactRequestFrame(9001L, 2, 7L, ImageFormat.RAW10, 1L))
        assertEquals(0, pair.pinCount)
    }
}
