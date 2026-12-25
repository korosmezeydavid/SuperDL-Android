package com.superdl.launcher.screenreader

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.view.WindowManager

/** A getBoundsInScreen koordinátáihoz tartozó teljes kijelző, rendszersávokkal. */
internal object ScreenReaderDisplay {
    fun size(context: Context): Point {
        val manager = context.getSystemService(WindowManager::class.java) ?: return Point()
        // MIÉRT: a displayMetrics alkalmazásterülete levághatja az alsó
        // lapfüleket. Az IME és a navigációs sáv méretét itt nem vonjuk le.
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val bounds = manager.maximumWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return Point(bounds.width(), bounds.height())
                }
            } catch (_: RuntimeException) {
            }
        }
        val size = Point()
        try {
            @Suppress("DEPRECATION")
            manager.defaultDisplay.getRealSize(size)
        } catch (_: RuntimeException) {
        }
        // Ismeretlen méretből nem találunk ki 1080x1920-as vágóterületet.
        return size
    }
}
