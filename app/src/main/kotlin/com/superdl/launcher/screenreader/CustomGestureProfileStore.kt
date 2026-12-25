package com.superdl.launcher.screenreader

import android.content.Context
import android.util.Log

/**
 * A telefonon tartott saját gesztusprofilok.
 *
 * A katalógusból érkező profil külön tárban marad, amíg a felhasználó át nem
 * veszi. Az átvett példány innentől a sajátja: a csomag frissítése nem írja felül.
 */
object CustomGestureProfileStore {

    private const val TAG = "SDL_GESTUREPROFILE"
    private const val PREFS = "superdl_custom_gesture_profiles"
    private const val KEY_LIST = "profiles"
    private const val KEY_PENDING_ID = "pending_id"
    private const val KEY_PENDING_COMMAND = "pending_command"
    private const val KEY_PRACTICE = "practice_id"

    data class Pending(val profileId: String, val command: String)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    internal fun document(context: Context): String? = prefs(context).getString(KEY_LIST, null)

    fun list(context: Context): List<CustomGestureProfile> {
        val raw = prefs(context).getString(KEY_LIST, null) ?: return emptyList()
        return GestureProfiles.parseDocument(raw)?.map { it.profile } ?: emptyList()
    }

    fun get(context: Context, id: String): CustomGestureProfile? =
        list(context).firstOrNull { it.id == id }

    fun active(context: Context): CustomGestureProfile? {
        val id = ScreenReaderPrefs.activeCustomId(context) ?: return null
        return get(context, id)
    }

    fun save(context: Context, profile: CustomGestureProfile) {
        val next = list(context).filter { it.id != profile.id } + profile
        prefs(context).edit().putString(KEY_LIST, GestureProfiles.exportPack(next)).apply()
    }

    fun delete(context: Context, id: String) {
        val next = list(context).filter { it.id != id }
        prefs(context).edit().putString(KEY_LIST, GestureProfiles.exportPack(next)).apply()
        if (!AppGestureProfileStore.removeCustomReferences(context, id)) {
            Log.w(TAG, "Az alkalmazas-hozzarendelesek takaritasa nem sikerult; a feloldo az alapertelmezettre ter vissza.")
        }
        if (practiceId(context) == id) clearPractice(context)
        pending(context)?.let { if (it.profileId == id) clearPending(context) }
    }

    fun nextName(context: Context): String {
        val names = list(context).map { it.name }.toSet()
        if ("Saját profil" !in names) return "Saját profil"
        var n = 2
        while ("Saját profil $n" in names) n++
        return "Saját profil $n"
    }

    fun setPending(context: Context, profileId: String, command: String) {
        prefs(context).edit()
            .putString(KEY_PENDING_ID, profileId)
            .putString(KEY_PENDING_COMMAND, command)
            .apply()
    }

    fun pending(context: Context): Pending? {
        val id = prefs(context).getString(KEY_PENDING_ID, null) ?: return null
        val command = prefs(context).getString(KEY_PENDING_COMMAND, null) ?: return null
        if (command !in GestureVocabulary.commands || get(context, id) == null) return null
        return Pending(id, command)
    }

    fun clearPending(context: Context) {
        prefs(context).edit().remove(KEY_PENDING_ID).remove(KEY_PENDING_COMMAND).apply()
    }

    fun setPractice(context: Context, profileId: String) {
        prefs(context).edit().putString(KEY_PRACTICE, profileId).apply()
    }

    fun practiceId(context: Context): String? = prefs(context).getString(KEY_PRACTICE, null)

    fun clearPractice(context: Context) {
        prefs(context).edit().remove(KEY_PRACTICE).apply()
    }

    /** Új azonosító, hogy egy átvett profil ne írja felül a helyit. */
    fun importCopy(context: Context, parsed: ParsedGestureProfile): CustomGestureProfile {
        val fresh = parsed.profile.copy(id = java.util.UUID.randomUUID().toString())
        save(context, fresh)
        Log.i(TAG, "profil atvéve: ${fresh.name}, kihagyva=${parsed.skipped}")
        return fresh
    }
}
