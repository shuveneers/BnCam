package com.bncam.core.engine

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FocusOwnershipStateTest {
    @Test
    fun timedTapAndTrackingExpireAtTheConfiguredDeadline() {
        for (duration in listOf(3000L, 5000L, 8000L, 12000L, 20000L)) {
            val hold = TapFocusHold(7, 1000, duration)
            val deadline = 1000 + duration
            for (owner in listOf(FocusOwner.TAP, FocusOwner.TRACK_ACQUIRING, FocusOwner.TRACK_TIMED)) {
                val state = FocusOwnershipState(owner)
                assertFalse(hold.shouldRestore(deadline - 1, 7, state))
                assertTrue(hold.shouldRestore(deadline, 7, state))
                assertTrue(hold.shouldRestore(deadline + 200, 7, state))
                assertFalse(hold.shouldRestore(deadline, 7, state.copy(aeLocked = true)))
                assertFalse(hold.shouldRestore(deadline, 7, state.copy(focusLocked = true)))
                assertFalse(hold.shouldRestore(deadline, 7, state.copy(trackingPinned = true)))
            }
        }
    }

    @Test
    fun queuedExpiryCannotRetireAnotherTapOrAnExplicitLock() {
        val old = TapFocusHold(1, 0, 3000)
        val next = TapFocusHold(2, 2999, 3000)
        val tap = FocusOwnershipState(FocusOwner.TAP)
        assertFalse(old.shouldRestore(3000, 2, tap))
        assertFalse(next.shouldRestore(5998, 2, tap))
        assertTrue(next.shouldRestore(5999, 2, tap))
        for (owner in listOf(FocusOwner.AUTO, FocusOwner.MANUAL, FocusOwner.AE_AF_LOCK,
            FocusOwner.TRACK_PINNED, FocusOwner.FACE_PRIORITY)) {
            assertFalse(next.shouldRestore(6000, 2, FocusOwnershipState(owner)))
        }
    }

    @Test
    fun facePriorityOnlyOwnsFromIdleFamily() {
        assertTrue(FocusOwnershipState(FocusOwner.AUTO).facePriorityMayOwn)
        assertTrue(FocusOwnershipState(FocusOwner.FACE_PRIORITY).facePriorityMayOwn)
        assertFalse(FocusOwnershipState(FocusOwner.TAP).facePriorityMayOwn)
        assertFalse(FocusOwnershipState(FocusOwner.TRACK_TIMED).facePriorityMayOwn)
        assertFalse(FocusOwnershipState(FocusOwner.MANUAL).facePriorityMayOwn)
    }

    @Test
    fun explicitUserOwnersAreUnambiguous() {
        assertTrue(FocusOwnershipState(FocusOwner.TAP).explicitUserOwner)
        assertTrue(FocusOwnershipState(FocusOwner.TRACK_PINNED).explicitUserOwner)
        assertTrue(FocusOwnershipState(FocusOwner.MANUAL).explicitUserOwner)
        assertTrue(FocusOwnershipState(FocusOwner.AE_AF_LOCK).explicitUserOwner)
        assertFalse(FocusOwnershipState(FocusOwner.AUTO).explicitUserOwner)
        assertFalse(FocusOwnershipState(FocusOwner.FACE_PRIORITY).explicitUserOwner)
    }
}
