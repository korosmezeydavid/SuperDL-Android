package com.superdl.launcher.screenreader

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** A jelenlegi ablakot olvassa; nem görget és nem indít OCR/hálózati kérést. */
internal object ScreenTextSnapshotReader {
    @Suppress("DEPRECATION")
    fun read(root: AccessibilityNodeInfo, width: Int, height: Int): ScreenTextSnapshot.Result {
        var visited = 0
        var incomplete = false
        fun readNode(node: AccessibilityNodeInfo, depth: Int): ScreenTextSnapshot.Node {
            if (depth > 40 || ++visited > 1_500) {
                incomplete = true
                return ScreenTextSnapshot.Node(sensitive = true)
            }
            return try {
                if (node.isPassword) return ScreenTextSnapshot.Node(sensitive = true)
                val children = mutableListOf<ScreenTextSnapshot.Node>()
                for (i in 0 until node.childCount) {
                    val child = try { node.getChild(i) } catch (_: Exception) { null }
                    if (child == null) {
                        incomplete = true
                        children += ScreenTextSnapshot.Node(sensitive = true)
                        continue
                    }
                    try { children += readNode(child, depth + 1) }
                    finally { runCatching { child.recycle() } }
                    if (visited >= 1_500) {
                        incomplete = true
                        if (i < node.childCount - 1) children += ScreenTextSnapshot.Node(sensitive = true)
                        break
                    }
                }
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val visible = node.isVisibleToUser && ScreenVisibility.mostlyOnScreen(
                    bounds.left, bounds.top, bounds.right, bounds.bottom, width, height, interactive = true
                )
                val own = node.text?.toString()?.takeIf { it.isNotBlank() }
                    ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                // Miért nem labelOf: az gyerekekből vagy azonosítóból is
                // következtethet; itt csak a tényleges saját szöveget másoljuk.
                ScreenTextSnapshot.Node(own, visible, children = children)
            } catch (_: Exception) {
                incomplete = true
                ScreenTextSnapshot.Node(sensitive = true)
            }
        }
        val result = ScreenTextSnapshot.capture(readNode(root, 0))
        return result.copy(truncated = result.truncated || incomplete)
    }
}
