package com.superdl.launcher.screenreader

import android.accessibilityservice.AccessibilityService

/**
 * A rendszer által felismert mozdulat száma és a profilfájlban használt név.
 * A Z mozdulat nem rendszergesztus: az iPhone-érintés külön ismeri fel.
 */
object GestureKeys {

    fun keyOf(gestureId: Int): String? = when (gestureId) {
        AccessibilityService.GESTURE_SWIPE_UP -> "swipe_up"
        AccessibilityService.GESTURE_SWIPE_DOWN -> "swipe_down"
        AccessibilityService.GESTURE_SWIPE_LEFT -> "swipe_left"
        AccessibilityService.GESTURE_SWIPE_RIGHT -> "swipe_right"
        AccessibilityService.GESTURE_SWIPE_UP_AND_DOWN -> "swipe_up_down"
        AccessibilityService.GESTURE_SWIPE_DOWN_AND_UP -> "swipe_down_up"
        AccessibilityService.GESTURE_SWIPE_UP_AND_LEFT -> "swipe_up_left"
        AccessibilityService.GESTURE_SWIPE_UP_AND_RIGHT -> "swipe_up_right"
        AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT -> "swipe_down_left"
        AccessibilityService.GESTURE_SWIPE_DOWN_AND_RIGHT -> "swipe_down_right"
        AccessibilityService.GESTURE_SWIPE_LEFT_AND_UP -> "swipe_left_up"
        AccessibilityService.GESTURE_SWIPE_LEFT_AND_DOWN -> "swipe_left_down"
        AccessibilityService.GESTURE_SWIPE_LEFT_AND_RIGHT -> "swipe_left_right"
        AccessibilityService.GESTURE_SWIPE_RIGHT_AND_LEFT -> "swipe_right_left"
        AccessibilityService.GESTURE_SWIPE_RIGHT_AND_UP -> "swipe_right_up"
        AccessibilityService.GESTURE_SWIPE_RIGHT_AND_DOWN -> "swipe_right_down"
        AccessibilityService.GESTURE_DOUBLE_TAP -> "double_tap"
        AccessibilityService.GESTURE_DOUBLE_TAP_AND_HOLD -> "double_tap_hold"
        AccessibilityService.GESTURE_2_FINGER_SINGLE_TAP -> "finger2_tap"
        AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP -> "finger2_double_tap"
        AccessibilityService.GESTURE_2_FINGER_TRIPLE_TAP -> "finger2_triple_tap"
        AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP_AND_HOLD -> "finger2_double_tap_hold"
        AccessibilityService.GESTURE_2_FINGER_SWIPE_UP -> "finger2_swipe_up"
        AccessibilityService.GESTURE_2_FINGER_SWIPE_DOWN -> "finger2_swipe_down"
        AccessibilityService.GESTURE_2_FINGER_SWIPE_LEFT -> "finger2_swipe_left"
        AccessibilityService.GESTURE_2_FINGER_SWIPE_RIGHT -> "finger2_swipe_right"
        AccessibilityService.GESTURE_3_FINGER_SINGLE_TAP -> "finger3_tap"
        AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP -> "finger3_double_tap"
        AccessibilityService.GESTURE_3_FINGER_TRIPLE_TAP -> "finger3_triple_tap"
        AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP_AND_HOLD -> "finger3_double_tap_hold"
        AccessibilityService.GESTURE_3_FINGER_SWIPE_UP -> "finger3_swipe_up"
        AccessibilityService.GESTURE_3_FINGER_SWIPE_DOWN -> "finger3_swipe_down"
        AccessibilityService.GESTURE_3_FINGER_SWIPE_LEFT -> "finger3_swipe_left"
        AccessibilityService.GESTURE_3_FINGER_SWIPE_RIGHT -> "finger3_swipe_right"
        AccessibilityService.GESTURE_4_FINGER_SWIPE_UP -> "finger4_swipe_up"
        AccessibilityService.GESTURE_4_FINGER_SWIPE_DOWN -> "finger4_swipe_down"
        AccessibilityService.GESTURE_4_FINGER_SWIPE_LEFT -> "finger4_swipe_left"
        AccessibilityService.GESTURE_4_FINGER_SWIPE_RIGHT -> "finger4_swipe_right"
        AccessibilityService.GESTURE_4_FINGER_SINGLE_TAP -> GestureVocabulary.RESERVED_GESTURE
        AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP -> "finger4_double_tap"
        AccessibilityService.GESTURE_4_FINGER_TRIPLE_TAP -> "finger4_triple_tap"
        AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP_AND_HOLD -> "finger4_double_tap_hold"
        else -> null
    }
}
