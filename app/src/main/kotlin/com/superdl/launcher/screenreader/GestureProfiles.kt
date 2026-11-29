package com.superdl.launcher.screenreader

import org.json.JSONArray
import org.json.JSONObject

/**
 * Egy saját gesztusprofil, és a fájl, amiben utazik.
 *
 * Egy mozdulat egy parancs. Egy parancshoz egy mozdulat tartozik: ha ugyanahhoz
 * a parancshoz új mozdulatot teszel, a régi helye felszabadul. Ami nincs
 * hozzárendelve, az a minta szerint megy tovább, tehát elég csak azt áttenni,
 * ami nem áll kézre.
 */
data class GestureBinding(val gesture: String, val command: String)

data class CustomGestureProfile(
    val id: String,
    val name: String,
    val description: String,
    val author: String,
    val base: String,
    val bindings: List<GestureBinding>
)

data class ParsedGestureProfile(val profile: CustomGestureProfile, val skipped: Int)

sealed class AssignResult {
    data class Saved(val profile: CustomGestureProfile) : AssignResult()
    data class Occupied(val command: String) : AssignResult()
    data object Reserved : AssignResult()
    data object UnknownGesture : AssignResult()
    data object UnknownCommand : AssignResult()
}

object GestureProfiles {

    private val bases = setOf(GestureVocabulary.EMPTY, "SUPER_DL", "TALKBACK", "VOICE_OVER")

    fun assign(
        profile: CustomGestureProfile,
        gesture: String,
        command: String,
        replace: Boolean
    ): AssignResult {
        if (gesture == GestureVocabulary.RESERVED_GESTURE) return AssignResult.Reserved
        if (gesture !in GestureVocabulary.gestures) return AssignResult.UnknownGesture
        if (command !in GestureVocabulary.commands) return AssignResult.UnknownCommand
        val occupied = profile.bindings.firstOrNull { it.gesture == gesture && it.command != command }
        if (occupied != null && !replace) return AssignResult.Occupied(occupied.command)
        val next = profile.bindings.filter { it.gesture != gesture && it.command != command } +
            GestureBinding(gesture, command)
        return AssignResult.Saved(profile.copy(bindings = next))
    }

    fun clearCommand(profile: CustomGestureProfile, command: String): CustomGestureProfile =
        profile.copy(bindings = profile.bindings.filter { it.command != command })

    fun clearGesture(profile: CustomGestureProfile, gesture: String): CustomGestureProfile =
        profile.copy(bindings = profile.bindings.filter { it.gesture != gesture })

    fun commandFor(profile: CustomGestureProfile, gesture: String): String? =
        profile.bindings.firstOrNull { it.gesture == gesture }?.command

    fun gestureFor(profile: CustomGestureProfile, command: String): String? =
        profile.bindings.firstOrNull { it.command == command }?.gesture

    fun summary(profile: CustomGestureProfile): String {
        val assigned = if (profile.bindings.isEmpty()) {
            "Még egyetlen saját mozdulat sincs."
        } else {
            profile.bindings.joinToString(" ") {
                "${GestureVocabulary.gestureLabel(it.gesture)}: ${GestureVocabulary.commandLabel(it.command)}."
            }
        }
        val about = profile.description.takeIf { it.isNotBlank() }?.let { "$it " }.orEmpty()
        val rest = if (profile.base == GestureVocabulary.EMPTY) {
            "A többi mozdulat nem csinál semmit."
        } else {
            "A többi mozdulat a minta szerint megy."
        }
        return "${profile.name}. Minta: ${GestureVocabulary.baseLabel(profile.base)}. " +
            about + assigned + " " + rest
    }

    fun exportPack(profiles: List<CustomGestureProfile>): String = JSONObject().apply {
        put("formatum", GestureVocabulary.FORMAT)
        put("profilok", JSONArray().apply { profiles.forEach { put(toJson(it)) } })
    }.toString(2)

    /**
     * Egy elküldött fájl vagy egy katalóguscsomag. Az újabb formátumot nem
     * találjuk ki: inkább kimarad, mint hogy félreolvassuk. Az ismeretlen
     * mozdulatot kihagyjuk, a profil többi része megmarad.
     */
    fun parseDocument(text: String): List<ParsedGestureProfile>? = try {
        val root = JSONObject(text)
        if (root.optInt("formatum", 1) > GestureVocabulary.FORMAT) {
            null
        } else {
            val arr = root.optJSONArray("profilok")
            when {
                arr != null -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { parseOne(it) }
                root.has("minta") -> listOf(parseOne(root))
                else -> null
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun parseOne(o: JSONObject): ParsedGestureProfile {
        var skipped = 0
        val bindings = mutableListOf<GestureBinding>()
        val arr = o.optJSONArray("hozzarendelesek") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val gesture = item.optString("mozdulat")
            val command = item.optString("parancs")
            if (gesture == GestureVocabulary.RESERVED_GESTURE ||
                gesture !in GestureVocabulary.gestures ||
                command !in GestureVocabulary.commands ||
                bindings.any { it.gesture == gesture || it.command == command }
            ) {
                skipped++
                continue
            }
            bindings.add(GestureBinding(gesture, command))
        }
        val base = o.optString("minta").takeIf { it in bases } ?: "SUPER_DL"
        val name = o.optString("nev").trim().ifBlank { "Saját profil" }
        val id = o.optString("id").trim().ifBlank { "profil" }
        return ParsedGestureProfile(
            CustomGestureProfile(
                id = id,
                name = name,
                description = o.optString("leiras").trim(),
                author = o.optString("szerzo").trim(),
                base = base,
                bindings = bindings
            ),
            skipped
        )
    }

    private fun toJson(profile: CustomGestureProfile): JSONObject = JSONObject().apply {
        put("id", profile.id)
        put("nev", profile.name)
        put("leiras", profile.description)
        put("szerzo", profile.author)
        put("minta", profile.base)
        put("hozzarendelesek", JSONArray().apply {
            profile.bindings.forEach {
                put(JSONObject().put("mozdulat", it.gesture).put("parancs", it.command))
            }
        })
    }
}
