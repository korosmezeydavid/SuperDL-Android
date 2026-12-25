package com.superdl.launcher.screenreader

import android.content.Context
import android.os.Build

internal object AppGestureProfileStore {
    private const val KEY = "app_gesture_profiles_v1"
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("superdl_screenreader", Context.MODE_PRIVATE)
    private data class Input(val global: String, val mappings: String?, val custom: String?,
                             val pkg: String?, val sdk: Int, val temporary: String?)
    private data class Cached(val input: Input, val value: AppGestureProfilePolicy.Selection)
    @Volatile private var cached: Cached? = null

    fun mappings(context: Context): Map<String, String>? = try {
        AppGestureProfileMappings.decode(prefs(context).getString(KEY, null))
    } catch (_: Exception) { null }

    fun profiles(context: Context): List<CustomGestureProfile> = runCatching {
        CustomGestureProfileStore.list(context)
    }.getOrDefault(emptyList())

    fun available(context: Context): List<AppGestureProfilePolicy.Selection> {
        val own = profiles(context)
        return (listOf("SUPER_DL", "TALKBACK", "VOICE_OVER") + own.map { "custom:${it.id}" })
            .mapNotNull { AppGestureProfilePolicy.profile(it, own, Build.VERSION.SDK_INT) }
    }

    fun resolve(context: Context, packageName: String?, temporary: String? = null): AppGestureProfilePolicy.Selection {
        val global = ScreenReaderPrefs.selectedGestureProfileKey(context)
        val raw = runCatching { prefs(context).getString(KEY, null) }.getOrNull()
        val document = runCatching { CustomGestureProfileStore.document(context) }.getOrNull()
        val input = Input(global, raw, document, packageName, Build.VERSION.SDK_INT, temporary)
        cached?.takeIf { it.input == input }?.let { return it.value }
        val own = document?.let { GestureProfiles.parseDocument(it)?.map { row -> row.profile } }.orEmpty()
        val assigned = packageName?.let { AppGestureProfileMappings.decode(raw)?.get(it) }
        val value = AppGestureProfilePolicy.resolve(global, assigned, own, Build.VERSION.SDK_INT, temporary)
        cached = Cached(input, value)
        return value
    }

    @Synchronized fun assign(context: Context, packageName: String, key: String?): Boolean {
        if (!AppGestureProfileMappings.validPackage(packageName) ||
            packageName.startsWith(context.packageName.removeSuffix(".debug"))) return false
        if (key != null && AppGestureProfilePolicy.profile(key, profiles(context), Build.VERSION.SDK_INT) == null) return false
        return change(context) { old -> old.toMutableMap().apply {
            if (key == null) remove(packageName) else put(packageName, key)
        } }
    }

    @Synchronized fun removeCustomReferences(context: Context, id: String): Boolean =
        change(context) { old -> old.filterValues { it != "custom:$id" } }

    private fun change(context: Context, transform: (Map<String, String>) -> Map<String, String>): Boolean = try {
        val storage = prefs(context)
        AppGestureProfileMappings.update(
            read = { storage.getString(KEY, null) },
            write = { raw ->
                val editor = storage.edit()
                if (raw == null) editor.remove(KEY) else editor.putString(KEY, raw)
                editor.commit()
            }, change = transform
        )
    } catch (_: Exception) { false }
}
