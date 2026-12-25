package com.superdl.launcher.screenreader

import org.json.JSONObject

/** A globális választást nem írjuk át attól, hogy egy alkalmazás kivételt kap. */
internal object AppGestureProfilePolicy {
    const val CUSTOM = "custom:"
    enum class Source { DEFAULT, APPLICATION, TEMPORARY }
    data class Selection(val key: String, val shell: String, val label: String,
                         val customId: String? = null, val source: Source = Source.DEFAULT,
                         val unavailableAssignment: Boolean = false)

    fun profile(key: String?, custom: List<CustomGestureProfile>, sdk: Int): Selection? {
        if (key == null) return null
        if (key.startsWith(CUSTOM)) {
            val id = key.removePrefix(CUSTOM)
            val own = custom.firstOrNull { it.id == id } ?: return null
            val shell = if (own.base == GestureVocabulary.EMPTY) {
                if (sdk >= 30) "TALKBACK" else "SUPER_DL"
            } else own.base
            if (!supported(shell, sdk)) return null
            return Selection(key, shell, own.name, id)
        }
        if (!supported(key, sdk)) return null
        val name = when (key) { "VOICE_OVER" -> "iPhone"; "TALKBACK" -> "TalkBack"; else -> "Super DL" }
        return Selection(key, key, name)
    }

    fun resolve(global: String?, assigned: String?, custom: List<CustomGestureProfile>, sdk: Int,
                temporary: String? = null): Selection {
        profile(temporary, custom, sdk)?.let { return it.copy(source = Source.TEMPORARY) }
        profile(assigned, custom, sdk)?.let { return it.copy(source = Source.APPLICATION) }
        val fallback = profile(global, custom, sdk) ?: profile("SUPER_DL", custom, sdk)!!
        return fallback.copy(unavailableAssignment = assigned != null)
    }

    private fun supported(base: String, sdk: Int): Boolean = when (base) {
        "SUPER_DL" -> true
        "TALKBACK" -> sdk >= 30
        "VOICE_OVER" -> sdk >= 31
        else -> false
    }
}

/** A nyers mentés hibájánál nem írjuk felül üres listával a többi hozzárendelést. */
internal object AppGestureProfileMappings {
    fun validPackage(value: String): Boolean = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+").matches(value)

    fun decode(raw: String?): Map<String, String>? {
        if (raw == null) return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val result = linkedMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.get(key)
                if (!validPackage(key) || value !is String || value.isBlank()) return null
                result[key] = value
            }
            result
        } catch (_: Exception) { null }
    }

    fun encode(values: Map<String, String>): String {
        val obj = JSONObject()
        values.toSortedMap().forEach { (key, value) -> obj.put(key, value) }
        return obj.toString()
    }

    fun update(read: () -> String?, write: (String?) -> Boolean,
               change: (Map<String, String>) -> Map<String, String>): Boolean {
        val before = try { read() } catch (_: Exception) { return false }
        val values = decode(before) ?: return false
        val updated = try { change(values) } catch (_: Exception) { return false }
        if (updated == values) return true
        val after = try { encode(updated) } catch (_: Exception) { return false }
        return try {
            if (write(after)) true else { runCatching { write(before) }; false }
        } catch (_: Exception) { runCatching { write(before) }; false }
    }
}
