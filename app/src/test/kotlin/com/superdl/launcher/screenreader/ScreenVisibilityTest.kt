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
    @Test fun bottomTabsUseTheFullDisplayRatherThanTheAppHeight() {
        // Az 1.92.0 ugyanazt a képernyőkoordinátát a rövidebb appterülethez mérte.
        assertFalse(ScreenVisibility.mostlyOnScreen(0, 2320, 216, 2400, 1080, 2280))
        assertTrue(ScreenVisibility.mostlyOnScreen(0, 2320, 216, 2400, 1080, 2400))
    }

    @Test fun aMostlyClippedTabRemainsReachable() {
        assertTrue(ScreenVisibility.mostlyOnScreen(1050, 2240, 1200, 2380, 1080, 2400))
    }

    @Test fun theMessengerComposerAboveTheKeyboardRemainsReachable() {
        assertTrue(ScreenVisibility.mostlyOnScreen(20, 1480, 1060, 1580, 1080, 2400, true))
    }

    @Test fun evenALargePartiallyVisibleEditableControlRemainsReachable() {
        assertTrue(ScreenVisibility.mostlyOnScreen(0, 2300, 1080, 4700, 1080, 2400, true))
    }

    @Test fun entirelyOffscreenControlsAreNotRestored() {
        assertFalse(ScreenVisibility.mostlyOnScreen(0, 2400, 1080, 2500, 1080, 2400, true))
        assertFalse(ScreenVisibility.mostlyOnScreen(-200, 400, -1, 500, 1080, 2400, true))
    }

    @Test fun unknownDisplaySizeDoesNotHideTheBottomRegion() {
        assertTrue(ScreenVisibility.mostlyOnScreen(0, 2500, 200, 2600, 0, 0))
    }

    @Test fun landscapeSideTabsAndTopClippingRemainReachable() {
        assertTrue(ScreenVisibility.mostlyOnScreen(2380, 200, 2480, 400, 2400, 1080))
        assertTrue(ScreenVisibility.mostlyOnScreen(20, -80, 120, 20, 2400, 1080))
    }

    @Test fun aLargeNonInteractivePageStillNeedsHalfItsAreaVisible() {
        assertTrue(ScreenVisibility.mostlyOnScreen(0, 1200, 1080, 3600, 1080, 2400))
        assertFalse(ScreenVisibility.mostlyOnScreen(0, 1201, 1080, 3601, 1080, 2400))
    }
}
