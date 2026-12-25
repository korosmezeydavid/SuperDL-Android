package com.superdl.launcher.games.kpo

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.random.Random

/**
 * Kő-papír-olló és Répa-nyuszi-pisztoly – a játék MAGJA (Android nélkül, JVM-en tesztelhető).
 *
 * A Windows-SuperDL `kpo.py`-jának PONTOS párja: ugyanaz a `kpo_szovegek.json`
 * (assets), ugyanaz a szabály (az i-edik elem üti az (i-1)-ediket, körbe),
 * és BÁJTRA ugyanaz az online protokoll a `kpo:` előtagú Ably-szobában – így a
 * telefonos és a gépes játékos egymás ellen is játszhat.
 *
 * Csalni nem lehet: minden körben előbb csak a választás LENYOMATA megy át
 * (SHA-256 a „kör:választás:só" szövegből), és csak akkor a választás, amikor a
 * másik lenyomata már megjött.
 */
class KpoData(json: String) {
    val root = JSONObject(json)
    val variants: Map<String, Variant>
    init {
        val v = root.getJSONObject("valtozatok")
        variants = v.keys().asSequence().associateWith { Variant(it, v.getJSONObject(it)) }
    }

    fun variant(key: String): Variant = variants[key] ?: variants.getValue("kpo")

    fun styleText(style: String): String =
        root.optJSONObject("gep_stilus")?.optString(style, style) ?: style

    /** Egy véletlen beszólás a `beszolasok` listából, kitöltve. */
    fun taunt(kind: String, rnd: Random = Random.Default, vararg names: Pair<String, String>): String {
        val arr = root.getJSONObject("beszolasok").optJSONArray(kind) ?: return ""
        if (arr.length() == 0) return ""
        var s = arr.getString(rnd.nextInt(arr.length()))
        for ((k, v) in names) s = s.replace("{$k}", v)
        return s
    }
}

class Variant(val key: String, o: JSONObject) {
    val name: String = o.getString("nev")
    val items: List<String> = o.getJSONArray("elemek").let { a -> List(a.length()) { a.getString(it) } }
    private val names = o.getJSONObject("nevek")
    val countdown: String = o.optString("visszaszamlalas", "")
    val rule: String = o.optString("szabaly", "")
    private val hits = o.getJSONObject("utes")
    private val sounds = o.optJSONObject("hang") ?: JSONObject()
    private val draws = o.optJSONObject("dontetlen") ?: JSONObject()

    fun index(item: String): Int = items.indexOf(item)
    fun nameOf(item: String): String = names.optString(item, item)
    fun hitText(pair: String): String = hits.optString(pair, "")
    fun hitSound(pair: String): String = sounds.optString(pair, "")
    fun hitPairs(): List<String> = hits.keys().asSequence().toList()
    fun soundNames(): Set<String> = sounds.keys().asSequence().map { sounds.getString(it) }.toSet()
    fun drawLines(item: String): List<String> =
        draws.optJSONArray(item)?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
}

object KpoRules {
    /** +1, ha az `a` indexű elem üti a `b`-t; -1, ha fordítva; 0 döntetlen. */
    fun result(a: Int, b: Int): Int = when {
        a == b -> 0
        Math.floorMod(a - b, 3) == 1 -> 1
        else -> -1
    }

    data class Round(val result: Int, val text: String, val sound: String)

    /** Egy kör a TE szemszögedből. */
    fun round(v: Variant, me: String, other: String, rnd: Random = Random.Default): Round {
        val e = result(v.index(me), v.index(other))
        if (e == 0) {
            val lines = v.drawLines(me).ifEmpty { listOf("Döntetlen!") }
            return Round(0, lines[rnd.nextInt(lines.size)], "kpo_dontetlen")
        }
        val pair = if (e > 0) "$me>$other" else "$other>$me"
        return Round(e, v.hitText(pair), v.hitSound(pair))
    }

    fun matchText(rounds: Int): String =
        if (rounds <= 1) "egy kör, egy döntés"
        else "$rounds körös meccs – ${rounds / 2 + 1} nyert körig"
}

// ===================================================================== gép

interface Machine {
    fun observe(otherIdx: Int)
    fun choose(): Int
}

class LuckyMachine(private val rnd: Random = Random.Default) : Machine {
    override fun observe(otherIdx: Int) {}
    override fun choose(): Int = rnd.nextInt(3)
}

/** Figyeli a szokásaidat (mit választasz, és mit egy adott választás után). */
class CleverMachine(private val rnd: Random = Random.Default) : Machine {
    private val freq = IntArray(3)
    private val trans = Array(3) { IntArray(3) }
    private var prev = -1

    override fun observe(otherIdx: Int) {
        freq[otherIdx]++
        if (prev >= 0) trans[prev][otherIdx]++
        prev = otherIdx
    }

    fun predict(): Int? {
        val row = when {
            prev >= 0 && trans[prev].sum() >= 2 -> trans[prev]
            freq.sum() >= 3 -> freq
            else -> return null
        }
        val max = row.max()
        val best = row.indices.filter { row[it] == max }
        return best[rnd.nextInt(best.size)]
    }

    override fun choose(): Int {
        val p = predict()
        if (p == null || rnd.nextDouble() > HIT_CHANCE) return rnd.nextInt(3)
        return (p + 1) % 3
    }

    companion object { const val HIT_CHANCE = 0.75 }
}

fun machine(style: String, rnd: Random = Random.Default): Machine =
    if (style == "ravasz") CleverMachine(rnd) else LuckyMachine(rnd)

// ===================================================================== meccs

class Match(rounds: Int = 3) {
    val rounds = maxOf(1, rounds)
    val target = this.rounds / 2 + 1
    var me = 0; private set
    var other = 0; private set
    var played = 0; private set

    fun record(e: Int) {
        played++
        if (e > 0) me++ else if (e < 0) other++
    }

    val over: Boolean get() = me >= target || other >= target
    val won: Boolean get() = me >= target
    fun score(otherName: String): String = "Állás: Te $me, $otherName $other."
}

// ===================================================================== online

object KpoHash {
    /** A választás lenyomata – a PC pontosan így számolja (UTF-8, hex, kisbetű). */
    fun of(round: Int, item: String, salt: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest("$round:$item:$salt".toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    private val sr = SecureRandom()
    fun hex(bytes: Int): String {
        val b = ByteArray(bytes); sr.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }
}

/** Esemény a felületnek (a PC `OnlineJatek.fogad` eseményeinek párja). */
sealed class KpoEvent {
    data class Joined(val name: String) : KpoEvent()
    data class Started(val other: String, val variant: String, val rounds: Int) : KpoEvent()
    object Full : KpoEvent()
    data class OtherReady(val name: String) : KpoEvent()
    data class RoundDone(val result: Int, val me: String, val other: String, val text: String, val sound: String) : KpoEvent()
    data class MatchOver(val won: Boolean) : KpoEvent()
    data class Cheat(val name: String) : KpoEvent()
    data class Left(val name: String) : KpoEvent()
    data class Chat(val name: String, val text: String) : KpoEvent()
    data class RematchAsked(val name: String) : KpoEvent()
}

/**
 * Egy online meccs KÉT játékos között, a szállítástól függetlenül.
 * `send(tipus, adat)` küld a szobába; `receive(tipus, ki, adat)` dolgozza fel a
 * beérkezőt, és eseményeket ad vissza. Üzenetek (mind „pid"-del): csatlakozott,
 * start, tele, tipp, felfed, ujra_ker, kilep, csevej – a PC-vel azonosan.
 */
class KpoOnline(
    private val data: KpoData,
    val myName: String,
    val host: Boolean,
    private val send: (String, JSONObject) -> Unit,
    val pid: String = KpoHash.hex(5),
    variantKey: String = "kpo",
    rounds: Int = 3,
    private val rnd: Random = Random.Default
) {
    var variant: Variant = data.variant(variantKey); private set
    var rounds: Int = rounds; private set
    var otherPid = ""; private set
    var otherName = ""; private set
    var phase = "lobbi"; private set       // lobbi / jatek / vege
    var match = Match(rounds); private set
    var round = 1; private set

    private var mine: Pair<String, String>? = null
    private var mineRevealed = false
    private var otherHash: String? = null
    private var otherReveal: Pair<String, String>? = null
    private val pending = HashMap<Int, String>()

    private fun newRound(n: Int) {
        round = n; mine = null; mineRevealed = false; otherHash = null; otherReveal = null
        pending.remove(n)?.let { otherHash = it }
    }

    private fun out(type: String, d: JSONObject = JSONObject()) {
        d.put("pid", pid)
        send(type, d)
    }

    fun announce() = out("csatlakozott", JSONObject().put("nev", myName))

    fun start(variantKey: String? = null, rounds: Int? = null): Boolean {
        if (!host || otherPid.isEmpty()) return false
        if (variantKey != null) variant = data.variant(variantKey)
        if (rounds != null) this.rounds = rounds
        out("start", JSONObject()
            .put("valtozat", variant.key).put("kor_db", this.rounds)
            .put("host", JSONObject().put("pid", pid).put("nev", myName))
            .put("vendeg", JSONObject().put("pid", otherPid).put("nev", otherName)))
        startLocal()
        return true
    }

    private fun startLocal() {
        phase = "jatek"; match = Match(rounds); pending.clear(); newRound(1)
    }

    fun rematch(): Boolean = if (host) start() else { out("ujra_ker"); true }
    fun leave() { try { out("kilep") } catch (_: Exception) { } }
    fun chat(text: String) { val t = text.trim(); if (t.isNotEmpty()) out("csevej", JSONObject().put("szoveg", t)) }
    fun chosen(): Boolean = mine != null

    fun choose(item: String): List<KpoEvent> {
        if (phase != "jatek" || mine != null || item !in variant.items) return emptyList()
        val salt = KpoHash.hex(8)
        mine = item to salt
        out("tipp", JSONObject().put("kor", round).put("hash", KpoHash.of(round, item, salt)))
        return revealIfReady()
    }

    private fun revealIfReady(): List<KpoEvent> {
        val m = mine
        if (m != null && otherHash != null && !mineRevealed) {
            mineRevealed = true
            out("felfed", JSONObject().put("kor", round).put("valasztas", m.first).put("so", m.second))
        }
        return finishIfReady()
    }

    private fun finishIfReady(): List<KpoEvent> {
        val m = mine ?: return emptyList()
        val o = otherReveal ?: return emptyList()
        if (!mineRevealed) return emptyList()
        if (o.first !in variant.items || KpoHash.of(round, o.first, o.second) != otherHash) {
            newRound(round)
            return listOf(KpoEvent.Cheat(otherName))
        }
        val r = KpoRules.round(variant, m.first, o.first, rnd)
        match.record(r.result)
        val evs = mutableListOf<KpoEvent>(KpoEvent.RoundDone(r.result, m.first, o.first, r.text, r.sound))
        if (match.over) {
            phase = "vege"
            evs += KpoEvent.MatchOver(match.won)
        } else newRound(round + 1)
        return evs
    }

    fun receive(type: String, ki: String, d: JSONObject): List<KpoEvent> {
        val p = d.optString("pid", "")
        if (p.isEmpty() || p == pid) return emptyList()
        val name = d.optString("nev", "").ifEmpty { ki.ifEmpty { "Valaki" } }

        when (type) {
            "csatlakozott" -> {
                if (!host) return emptyList()
                if (otherPid.isNotEmpty() && p != otherPid) {
                    out("tele", JSONObject().put("cimzett", p)); return emptyList()
                }
                val isNew = otherPid.isEmpty()
                otherPid = p; otherName = name
                return if (isNew) listOf(KpoEvent.Joined(name)) else emptyList()
            }
            "tele" -> return if (d.optString("cimzett") == pid) listOf(KpoEvent.Full) else emptyList()
            "start" -> {
                if (host) return emptyList()
                val guest = d.optJSONObject("vendeg") ?: JSONObject()
                if (guest.optString("pid") != pid)
                    return if (phase == "lobbi" && otherPid.isEmpty()) listOf(KpoEvent.Full) else emptyList()
                val h = d.optJSONObject("host") ?: JSONObject()
                otherPid = h.optString("pid", p); otherName = h.optString("nev", "Ellenfél")
                variant = data.variant(d.optString("valtozat", "kpo"))
                rounds = d.optInt("kor_db", 3).coerceAtLeast(1)
                startLocal()
                return listOf(KpoEvent.Started(otherName, variant.key, rounds))
            }
            "csevej" -> {
                val t = d.optString("szoveg", "").trim()
                val n = if (p == otherPid) otherName else name
                return if (t.isNotEmpty()) listOf(KpoEvent.Chat(n, t)) else emptyList()
            }
        }
        if (p != otherPid) return emptyList()

        when (type) {
            "tipp" -> {
                val k = d.optInt("kor", 0)
                val h = d.optString("hash", "")
                if (phase != "jatek" || h.isEmpty()) return emptyList()
                if (k > round) { pending[k] = h; return emptyList() }
                if (k != round || otherHash != null) return emptyList()
                otherHash = h
                return listOf<KpoEvent>(KpoEvent.OtherReady(otherName)) + revealIfReady()
            }
            "felfed" -> {
                val k = d.optInt("kor", 0)
                if (phase != "jatek" || k != round || otherReveal != null) return emptyList()
                otherReveal = d.optString("valasztas", "") to d.optString("so", "")
                return finishIfReady()
            }
            "ujra_ker" -> {
                if (host && (phase == "vege" || phase == "jatek")) {
                    start()
                    return listOf(KpoEvent.RematchAsked(otherName), KpoEvent.Started(otherName, variant.key, rounds))
                }
                return emptyList()
            }
            "kilep" -> {
                phase = "lobbi"
                val n = otherName
                if (host) { otherPid = ""; otherName = "" }
                return listOf(KpoEvent.Left(n))
            }
        }
        return emptyList()
    }
}

/** A játék összes hangja (res/raw/<név>.wav) – a teszt ellenőrzi, hogy a JSON-nal egyezik. */
object KpoSoundNames {
    val ALL = listOf(
        "kpo_ko_utes", "kpo_papir_utes", "kpo_ollo_utes",
        "rnp_nyuszi_utes", "rnp_pisztoly_utes", "rnp_repa_utes",
        "kpo_dontetlen", "kpo_visszaszamlalas", "kpo_kor_nyer", "kpo_kor_veszit",
        "kpo_meccs_nyer", "kpo_meccs_veszit", "kpo_ellenfel_kesz", "kpo_belepett",
        "kpo_valasztas"
    )
}
