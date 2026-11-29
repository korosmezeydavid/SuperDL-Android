package com.superdl.launcher.screenreader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenVisibilityTest {
    @Test fun aFullyVisibleControlStays() {
        assertTrue(ScreenVisibility.mostlyOnScreen(20, 400, 120, 500, 1080, 2400))
    }

    @Test fun aPeekingNextVideoDropsOut() {
        assertFalse(ScreenVisibility.mostlyOnScreen(0, 2300, 1080, 4700, 1080, 2400))
    }

    @Test fun aControlCutByTheScreenEdgeStaysWhenMostOfItIsVisible() {
        assertTrue(ScreenVisibility.mostlyOnScreen(900, 1800, 1200, 1960, 1080, 2400))
    }

    @Test fun unknownBoundsAreKept() {
        assertTrue(ScreenVisibility.mostlyOnScreen(0, 0, 0, 0, 1080, 2400))
    }

    @Test fun aFullScreenVideoSortsAfterTheButtons() {
        val video = ScreenVisibility.readingKey(0, 0, 1080, 2400, 1080, 2400)
        val like = ScreenVisibility.readingKey(900, 900, 1040, 1040, 1080, 2400)
        assertTrue(video.first > like.first)
    }
}
