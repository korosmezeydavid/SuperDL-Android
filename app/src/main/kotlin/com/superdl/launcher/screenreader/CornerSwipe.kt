package com.superdl.launcher.screenreader

import android.accessibilityservice.AccessibilityService
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Egyujjas, kétágú söprés: először egy irány, utána egy másik.
 *
 * Az iPhone-profil Android 13-tól saját érintéskezelőt használ, és az
 * csak az egyenes söprést ismeri. A sarkos mozdulatot itt ismerjük fel,
 * még mielőtt egyetlen irányra laposodna.
 */
internal object CornerSwipe {
    fun classify(points: List<Pair<Float, Float>>, density: Float): Int? {
        if (points.size < 3 || density <= 0f) return null
        val start = points.first()
        val end = points.last()
        var cornerIndex = 1
        var cornerDistance = 0.0
        for (index in 1 until points.lastIndex) {
            val distance = distanceToChord(points[index], start, end)
            if (distance > cornerDistance) {
                cornerDistance = distance
                cornerIndex = index
            }
        }
        val minimumBend = 48.0 * density
        if (cornerDistance < minimumBend) return null
        val corner = points[cornerIndex]
        val first = axis(corner.first - start.first, corner.second - start.second, density) ?: return null
        val second = axis(end.first - corner.first, end.second - corner.second, density) ?: return null
        if (first == second) return null
        return gesture(first, second)
    }

    private fun axis(dx: Float, dy: Float, density: Float): Int? {
        if (hypot(dx.toDouble(), dy.toDouble()) < 64.0 * density) return null
        val horizontal = abs(dx)
        val vertical = abs(dy)
        return when {
            horizontal > vertical * 1.35f -> if (dx > 0f) RIGHT else LEFT
            vertical > horizontal * 1.35f -> if (dy < 0f) UP else DOWN
            else -> null
        }
    }

    private fun distanceToChord(
        point: Pair<Float, Float>,
        start: Pair<Float, Float>,
        end: Pair<Float, Float>
    ): Double {
        val dx = (end.first - start.first).toDouble()
        val dy = (end.second - start.second).toDouble()
        val length = hypot(dx, dy)
        if (length < 1.0) return hypot((point.first - start.first).toDouble(), (point.second - start.second).toDouble())
        val cross = (point.first - start.first) * dy - (point.second - start.second) * dx
        return abs(cross) / length
    }

    private fun gesture(first: Int, second: Int): Int? = when (first to second) {
        RIGHT to UP -> AccessibilityService.GESTURE_SWIPE_RIGHT_AND_UP
        RIGHT to DOWN -> AccessibilityService.GESTURE_SWIPE_RIGHT_AND_DOWN
        LEFT to UP -> AccessibilityService.GESTURE_SWIPE_LEFT_AND_UP
        LEFT to DOWN -> AccessibilityService.GESTURE_SWIPE_LEFT_AND_DOWN
        UP to LEFT -> AccessibilityService.GESTURE_SWIPE_UP_AND_LEFT
        UP to RIGHT -> AccessibilityService.GESTURE_SWIPE_UP_AND_RIGHT
        DOWN to LEFT -> AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT
        DOWN to RIGHT -> AccessibilityService.GESTURE_SWIPE_DOWN_AND_RIGHT
        RIGHT to LEFT -> AccessibilityService.GESTURE_SWIPE_RIGHT_AND_LEFT
        LEFT to RIGHT -> AccessibilityService.GESTURE_SWIPE_LEFT_AND_RIGHT
        UP to DOWN -> AccessibilityService.GESTURE_SWIPE_UP_AND_DOWN
        DOWN to UP -> AccessibilityService.GESTURE_SWIPE_DOWN_AND_UP
        else -> null
    }

    private const val RIGHT = 0
    private const val LEFT = 1
    private const val UP = 2
    private const val DOWN = 3
}
