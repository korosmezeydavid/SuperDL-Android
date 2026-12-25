package com.superdl.launcher.screenreader

import org.junit.Assert.*
import org.junit.Test

class ReaderMenuNavigationTest {
    @Test fun superDlRightActivatesAndLeftExitsInsteadOfMoving() {
        assertEquals(ReaderMenuNavigation.Action.ACTIVATE, ReaderMenuNavigation.action(true, "swipe_right"))
        assertEquals(ReaderMenuNavigation.Action.CLOSE, ReaderMenuNavigation.action(true, "swipe_left"))
    }
    @Test fun talkBackAndIPhoneHorizontalNavigationStaysUnchanged() {
        assertEquals(ReaderMenuNavigation.Action.NEXT, ReaderMenuNavigation.action(false, "swipe_right"))
        assertEquals(ReaderMenuNavigation.Action.PREVIOUS, ReaderMenuNavigation.action(false, "swipe_left"))
        assertEquals(ReaderMenuNavigation.Action.ACTIVATE, ReaderMenuNavigation.action(false, "double_tap"))
    }
    @Test fun upAndDownBrowseInEitherMenuStyle() {
        for (native in listOf(true, false)) {
            assertEquals(ReaderMenuNavigation.Action.NEXT, ReaderMenuNavigation.action(native, "swipe_down"))
            assertEquals(ReaderMenuNavigation.Action.PREVIOUS, ReaderMenuNavigation.action(native, "swipe_up"))
        }
    }
    @Test fun existingEscapeGesturesStillCloseTheMenu() {
        assertEquals(ReaderMenuNavigation.Action.CLOSE, ReaderMenuNavigation.action(false, "swipe_down_left"))
        assertEquals(ReaderMenuNavigation.Action.CLOSE, ReaderMenuNavigation.action(true, "finger3_tap"))
    }
    @Test fun unrecognizedGestureDoesNotActivateAnItem() {
        assertNull(ReaderMenuNavigation.action(true, null))
        assertNull(ReaderMenuNavigation.action(false, "finger4_swipe_right"))
    }
}
