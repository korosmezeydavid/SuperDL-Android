package com.superdl.launcher.search

import android.content.Context

/**
 * Az Internet kereső legutóbbi kimenetele – a hibajelentésnek.
 *
 * MIÉRT KELL (Dávid, 2026-09-30): a „kidobott a menübe" jelentésben semmi nem
 * látszott – se összeomlás, se hiba. Innentől a jelentés megmondja, mit
 * válaszolt a kereső legutóbb. A keresett szöveget szándékosan NEM tároljuk.
 */
object SearchDiagStore {

    private const val PREFS = "superdl_search_diag"
    private const val KEY_LAST = "last_outcome"
    private const val KEY_LAST_AT = "last_outcome_at"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun note(context: Context, description: String) {
        prefs(context).edit()
            .putString(KEY_LAST, description)
            .putLong(KEY_LAST_AT, System.currentTimeMillis())
            .apply()
    }

    /** A legutóbbi keresés leírása időponttal, vagy null, ha még nem volt. */
    fun last(context: Context): String? {
        val p = prefs(context)
        val text = p.getString(KEY_LAST, null)?.takeIf { it.isNotBlank() } ?: return null
        val at = p.getLong(KEY_LAST_AT, 0L)
        if (at <= 0L) return text
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(at))
        return "$stamp — $text"
    }
}
