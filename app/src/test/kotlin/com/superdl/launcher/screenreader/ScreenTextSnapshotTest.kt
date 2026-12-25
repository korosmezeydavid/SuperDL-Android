package com.superdl.launcher.screenreader

import org.junit.Assert.*
import org.junit.Test

class ScreenTextSnapshotTest {
    private fun node(text: String? = null, vararg children: ScreenTextSnapshot.Node) =
        ScreenTextSnapshot.Node(text, children = children.toList())

    @Test fun listKeepsReadingOrderAndDoesNotLoseRepeatedNonAdjacentText() {
        val result = ScreenTextSnapshot.capture(node(null, node("Első"), node("Közös"), node("Második"), node("Közös")))
        assertEquals(listOf("Első", "Közös", "Második", "Közös"), result.lines)
        assertFalse(result.truncated)
    }

    @Test fun parentAndChildDuplicateIsSpokenOnlyOnceInTheSnapshot() {
        assertEquals(listOf("Lapfül"), ScreenTextSnapshot.capture(node("Lapfül", node("Lapfül"))).lines)
    }

    @Test fun passwordAlsoRemovesItsAggregatedAncestorText() {
        val password = ScreenTextSnapshot.Node("secret", sensitive = true)
        val root = node("Név és secret", node("Név"), password, node("Belépés"))
        assertEquals("Név\nBelépés", ScreenTextSnapshot.capture(root).text)
    }

    @Test fun passwordContainerDoesNotLeakItsChildren() {
        val root = ScreenTextSnapshot.Node(sensitive = true, children = listOf(node("secret")))
        assertTrue(ScreenTextSnapshot.capture(root).lines.isEmpty())
    }

    @Test fun invisibleContainerDoesNotHideItsVisibleChild() {
        val root = ScreenTextSnapshot.Node("rejtett", visible = false, children = listOf(node("Látható")))
        assertEquals(listOf("Látható"), ScreenTextSnapshot.capture(root).lines)
    }

    @Test fun offscreenTextIsNotCopied() {
        assertTrue(ScreenTextSnapshot.capture(ScreenTextSnapshot.Node("következő lap", visible = false)).lines.isEmpty())
    }

    @Test fun lineLimitIsReportedInsteadOfSilentlyDroppingContent() {
        val result = ScreenTextSnapshot.capture(node(null, node("egy"), node("kettő"), node("három")), maxLines = 2)
        assertEquals(listOf("egy", "kettő"), result.lines)
        assertTrue(result.truncated)
    }

    @Test fun characterLimitIncludesSeparators() {
        val result = ScreenTextSnapshot.capture(node(null, node("abc"), node("def")), maxChars = 5)
        assertEquals("abc\nd", result.text)
        assertTrue(result.truncated)
    }

    @Test fun clippingNeverLeavesAHalfEmoji() {
        val result = ScreenTextSnapshot.capture(node("a\uD83D\uDE00b"), maxChars = 2)
        assertEquals("a", result.text)
        assertTrue(result.truncated)
    }

    @Test fun blankAndMultilineContentIsNormalized() {
        assertEquals(listOf("Első sor", "Második"), ScreenTextSnapshot.capture(node("  Első\t sor\n\nMásodik  ")).lines)
    }

    @Test fun unreadDeepContentCannotLeakThroughAnAncestorSummary() {
        var deep = node("mély szöveg")
        repeat(45) { deep = node("összegzett titkos szöveg", deep) }
        val result = ScreenTextSnapshot.capture(deep)
        assertTrue(result.truncated)
        assertTrue(result.lines.isEmpty())
    }
}
