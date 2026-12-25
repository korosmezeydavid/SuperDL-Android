package com.superdl.launcher.screenreader

/** A saját menü sem fordíthatja meg a Super DL megszokott jobbra/balra jelentését. */
internal object ReaderMenuNavigation {
    enum class Action { NEXT, PREVIOUS, ACTIVATE, CLOSE }
    fun action(superDl: Boolean, gesture: String?): Action? = when (gesture) {
        "swipe_down" -> Action.NEXT
        "swipe_up" -> Action.PREVIOUS
        "swipe_right" -> if (superDl) Action.ACTIVATE else Action.NEXT
        "swipe_left" -> if (superDl) Action.CLOSE else Action.PREVIOUS
        "double_tap" -> Action.ACTIVATE
        "swipe_down_left", "finger3_tap" -> Action.CLOSE
        else -> null
    }
}
