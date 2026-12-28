package com.bncam.core.isp.raw

import java.nio.ByteBuffer
import java.nio.ReadOnlyBufferException
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class RawMasterLineageTest {
    private val a = RawMasterLineage("shot","A","lens/4/10",listOf(4L,6L,10L),listOf(6L),2,false,"raw")
    @Test fun sharingRequiresTheSameOwner() {
        assertEquals("SAME_NATIVE_MASTER",a.comparison(a))
        assertEquals("INDEPENDENT_MASTER",a.comparison(a.copy(id="B")))
        assertEquals("NOT_COMPARABLE",a.comparison(null))
        assertEquals("NOT_COMPARABLE",a.comparison(a.copy(capture="other")))
        assertEquals("DIFFERENT_ANCHOR",a.comparison(a.copy(id="B",anchor="lens/5/11")))
        assertEquals("DIFFERENT_SUPPORT_SET",a.comparison(a.copy(id="B",contributingSupports=listOf(4L))))
        assertEquals("DIFFERENT_FRAME_COUNT",a.comparison(a.copy(id="B",inputs=listOf(10L),contributing=1)))
        assertEquals("HDR_PROCESSING_MASTER",a.copy(hdr=true).comparison(a.copy(id="B")))
    }
    @Test fun supportSuffixPreservesHolesAndRejectsAnchorAsSupport() {
        val x=mapOf("rawFramesSelected" to "4","rawContributingSupportIndices" to "0,2,3,-1,")
        assertEquals(setOf(4,6),contributingIndices(x,8))
        assertTrue(contributingIndices(x,3).isEmpty())
    }
    @Test fun optionalObserverCannotReplaceTheAnchorOrSwallowCancellation() {
        for(enabled in listOf(false,true)) {
            var releases=0
            val calls=mutableListOf<Boolean>()
            val anchor=byteArrayOf(3,0,42,1)
            val actual=materializeWithOptionalObserver(enabled,{releases++}) { observe ->
                calls+=observe
                if(observe) error("observer submission failure")
                anchor
            }
            assertSame(anchor,actual)
            assertEquals(1,releases)
            assertEquals(if(enabled) listOf(true,false) else listOf(false),calls)
        }
        var released=false
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            materializeWithOptionalObserver<ByteArray>(true,{released=true}) {
                throw kotlinx.coroutines.CancellationException()
            }
        }
        assertTrue(released)
    }

    @Test fun corruptedMasterCannotBePublished() {
        val owner=NativeRaw16Buffer(ByteBuffer.allocateDirect(6),6,3,1)
        owner.rejectMutation()
        assertThrows(IllegalStateException::class.java) { owner.materializeForDng() }
        assertEquals(0,owner.managedMaterializationCount)
    }
    @Test fun concurrentBuildsKeepOwnSnapshotsAndSinglePublication() {
        val executor=Executors.newFixedThreadPool(4)
        try {
            val jobs=(1..64).map { i -> executor.submit<String> {
                val data=ByteBuffer.allocateDirect(6).put(byteArrayOf(1,2,3,4,5,i.toByte()))
                data.rewind()
                val owner=NativeRaw16Buffer(data,6,3,1,mergeSnapshot="shot=$i")
                owner.withDirectBuffer {
                    assertTrue(it.isReadOnly)
                    assertThrows(ReadOnlyBufferException::class.java) { it.put(0,0.toByte()) }
                }
                assertEquals(i.toByte(),owner.materializeForDng().last())
                assertThrows(IllegalStateException::class.java) { owner.materializeForDng() }
                assertEquals("shot=$i",owner.mergeSnapshot)
                owner.masterId
            }}
            assertEquals(64,jobs.map { it.get() }.toSet().size)
        } finally { executor.shutdownNow() }
    }
}
