package com.superdl.launcher.screenreader

import android.accessibilityservice.AccessibilityService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CornerSwipeTest {
    @Test fun aStraightSwipeIsNotACorner() {
        val line = (0..8).map { step -> step * 30f to 40f }
        assertNull(CornerSwipe.classify(line, 1f))
    }

    @Test fun rightThenUpIsTheScreenMapGesture() {
        val stroke = listOf(0f to 200f, 90f to 200f, 180f to 200f, 180f to 110f, 180f to 20f)
        assertEquals(
            AccessibilityService.GESTURE_SWIPE_RIGHT_AND_UP,
            CornerSwipe.classify(stroke, 1f)
        )
    }

    @Test fun leftThenUpStartsRouteRecordingOnTheIphoneProfile() {
        val stroke = listOf(200f to 80f, 110f to 80f, 20f to 80f, 20f to 10f, 20f to -70f)
        assertEquals(
            AccessibilityService.GESTURE_SWIPE_LEFT_AND_UP,
            CornerSwipe.classify(stroke, 1f)
        )
    }

    @Test fun downThenLeftRejectsACallOnTheIphoneProfile() {
        val stroke = listOf(40f to 0f, 40f to 90f, 40f to 180f, -40f to 180f, -120f to 180f)
        assertEquals(
            AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT,
            CornerSwipe.classify(stroke, 1f)
        )
    }

    @Test fun aShortHookDoesNotCountAsASecondLeg() {
        val stroke = listOf(0f to 0f, 40f to 0f, 70f to -12f)
        assertNull(CornerSwipe.classify(stroke, 1f))
    }
}
