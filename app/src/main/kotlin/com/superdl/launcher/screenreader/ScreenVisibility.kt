package com.superdl.launcher.screenreader

/**
 * Mi számít a képernyőn lévőnek, és milyen sorrendben érdemes felolvasni.
 *
 * A függőleges lapozók (TikTok és a hasonló hírfolyamok) a következő videót
 * egy keskeny sávban már láthatóvá teszik. A rendszer ezt is „látható”
 * elemnek mondja, ezért egy söprés átcsúszik a következő videó gombjaira,
 * mielőtt a jelenlegi videóval végeznél.
 */
internal object ScreenVisibility {

    /**
     * A részben látható vezérlők is elérhetők maradnak. Csak a legalább
     * képernyőnyi, nem interaktív lapfelületre alkalmazunk 50%-os küszöböt.
     * MIÉRT: egy szélső lapfül vagy az IME fölötti mező keskeny látható
     * része is használható; nem azonos a következő videó előnézetével.
     */
    fun mostlyOnScreen(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        screenWidth: Int,
        screenHeight: Int,
        interactive: Boolean = false
    ): Boolean {
        if (screenWidth <= 0 || screenHeight <= 0) return true
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return true
        val visibleWidth = overlap(left, right, 0, screenWidth)
        val visibleHeight = overlap(top, bottom, 0, screenHeight)
        if (visibleWidth <= 0 || visibleHeight <= 0) return false
        val area = width.toLong() * height
        val screenArea = screenWidth.toLong() * screenHeight
        if (interactive || area < screenArea) return true
        return visibleWidth.toLong() * visibleHeight * 2 >= area
    }

    /** Azonos sorba kerül, ami nagyjából egy magasságban van. */
    fun rowOf(top: Int): Int = top.floorDiv(48)

    /**
     * Olvasási sorrend: fentről le, egy sorban balról jobbra.
     * A képernyő nagyját kitöltő felület (a videó maga) a lista végére kerül,
     * hogy ne előzze meg a feliratot és a gombokat.
     */
    fun readingKey(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        screenWidth: Int,
        screenHeight: Int
    ): Pair<Int, Int> {
        val width = (right - left).coerceAtLeast(0)
        val height = (bottom - top).coerceAtLeast(0)
        val screen = screenWidth.toLong() * screenHeight
        val area = width.toLong() * height
        if (screen > 0 && area * 5 >= screen * 3) return Int.MAX_VALUE to left
        return rowOf(top) to left
    }

    private fun overlap(start: Int, end: Int, windowStart: Int, windowEnd: Int): Int {
        val from = maxOf(start, windowStart)
        val to = minOf(end, windowEnd)
        return (to - from).coerceAtLeast(0)
    }
}
