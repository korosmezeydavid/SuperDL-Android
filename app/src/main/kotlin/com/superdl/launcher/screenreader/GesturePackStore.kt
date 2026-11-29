package com.superdl.launcher.screenreader

import android.content.Context
import android.util.Log
import com.superdl.launcher.catalog.CatalogStore
import com.superdl.launcher.catalog.ModuleType

/**
 * A katalógusból letöltött gesztusprofilok.
 *
 * Ugyanaz a fájl, amit egy ember elküld. A katalógusba csak átnézés után kerül,
 * és letöltés után sem kapcsol be magától: át kell venni saját példánynak.
 */
object GesturePackStore {

    private const val TAG = "SDL_GESTUREPACK"
    private const val PREFS = "superdl_gesture_pack_discards"

    @Volatile
    private var cache: List<CustomGestureProfile>? = null

    private fun discards(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun invalidate() {
        cache = null
    }

    fun isDiscarded(context: Context, id: String): Boolean =
        discards(context).getBoolean(id, false)

    fun discard(context: Context, id: String) {
        discards(context).edit().putBoolean(id, true).apply()
    }

    fun all(context: Context): List<CustomGestureProfile> {
        cache?.let { return it }
        val out = mutableListOf<CustomGestureProfile>()
        try {
            for (moduleId in CatalogStore.installedIds(context, ModuleType.GESTURE_PACK)) {
                val text = CatalogStore.readModule(context, moduleId) ?: continue
                val parsed = GestureProfiles.parseDocument(text) ?: continue
                parsed.forEach { out.add(it.profile) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "gesztuscsomag betoltes hiba: ${e.message}")
        }
        cache = out
        return out
    }
}
