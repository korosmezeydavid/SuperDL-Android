package com.superdl.launcher.screenreader

import org.junit.Assert.*
import org.junit.Test

class FallbackTapPlanTest {
    @Test fun explorationUsesOneRawTapInsideTemporaryRegion() {
        val plan = FallbackTapPlan.create(true, true, 60, 100)
        assertTrue(plan.passthrough)
        assertEquals(listOf(FallbackTapPlan.Stroke(80, 100)), plan.strokes)
    }

    @Test fun noExplorationNeedsNeitherBypassNorDoubleTap() {
        val plan = FallbackTapPlan.create(false, true, 60, 100)
        assertFalse(plan.passthrough)
        assertEquals(listOf(FallbackTapPlan.Stroke(0, 100)), plan.strokes)
    }

    @Test fun oldAndroidExplorationUsesActivationDoubleTap() {
        val plan = FallbackTapPlan.create(true, false, 60, 100)
        assertFalse(plan.passthrough)
        assertEquals(listOf(FallbackTapPlan.Stroke(0, 100), FallbackTapPlan.Stroke(160, 100)), plan.strokes)
    }

    @Test fun oldAndroidLongPressUsesTapThenHold() {
        val plan = FallbackTapPlan.create(true, false, 800, 100)
        assertEquals(FallbackTapPlan.Stroke(160, 800), plan.strokes.last())
        assertTrue(plan.timeoutMs > 960)
    }

    @Test fun rawLongPressKeepsItsDuration() {
        assertEquals(FallbackTapPlan.Stroke(80, 800), FallbackTapPlan.create(true, true, 800, 100).strokes.single())
    }

    @Test fun aSecondInjectionCannotCancelTheFirst() {
        val session = FallbackTapSession()
        val token = session.begin()!!
        assertNull(session.begin())
        assertTrue(session.pending)
        assertTrue(session.finish(token))
        assertFalse(session.pending)
    }

    @Test fun lateCallbackCannotClearANewerTap() {
        val session = FallbackTapSession()
        val first = session.begin()!!
        session.finish(first)
        val second = session.begin()!!
        assertFalse(session.finish(first))
        assertTrue(session.pending)
        assertTrue(session.finish(second))
    }

    @Test fun cancellingServiceInvalidatesOldCallbacks() {
        val session = FallbackTapSession()
        val old = session.begin()!!
        session.cancel()
        assertFalse(session.finish(old))
        assertNotNull(session.begin())
    }
}
