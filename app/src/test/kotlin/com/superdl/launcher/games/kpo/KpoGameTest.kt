package com.superdl.launcher.games.kpo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Kő-papír-olló / Répa-nyuszi-pisztoly – a mag tesztjei.
 *
 * A Windows-oldali tests/test_jatekok_kpo.py PÁRJA: ugyanazok a szabályok, és
 * UGYANAZ a lenyomat-tesztvektor – így a telefon és a PC biztosan érti egymást
 * egy online meccsen.
 */
class KpoGameTest {

    private val data = KpoData(File("src/main/assets/kpo_szovegek.json").readText(Charsets.UTF_8))

    @Test
    fun ket_valtozat() {
        assertEquals(setOf("kpo", "rnp"), data.variants.keys)
        assertEquals(listOf("ko", "papir", "ollo"), data.variant("kpo").items)
        assertEquals(listOf("repa", "nyuszi", "pisztoly"), data.variant("rnp").items)
    }

    @Test
    fun ki_kit_ut() {
        val esetek = listOf(
            Triple("kpo", "papir", "ko"), Triple("kpo", "ollo", "papir"), Triple("kpo", "ko", "ollo"),
            Triple("rnp", "nyuszi", "repa"), Triple("rnp", "pisztoly", "nyuszi"), Triple("rnp", "repa", "pisztoly"))
        for ((vk, w, l) in esetek) {
            val v = data.variant(vk)
            assertEquals(1, KpoRules.result(v.index(w), v.index(l)))
            assertEquals(-1, KpoRules.result(v.index(l), v.index(w)))
            val r1 = KpoRules.round(v, w, l)
            val r2 = KpoRules.round(v, l, w)
            assertEquals(1, r1.result); assertEquals(-1, r2.result)
            assertTrue(r1.text.isNotEmpty() && r1.sound.isNotEmpty())
            assertEquals(r1.text, r2.text)
        }
    }

    @Test
    fun david_szabalya() {
        val v = data.variant("rnp")
        assertTrue(KpoRules.round(v, "nyuszi", "repa").text.contains("megeszi"))
        assertTrue(KpoRules.round(v, "pisztoly", "nyuszi").text.contains("lelövi"))
        assertTrue(KpoRules.round(v, "repa", "pisztoly").text.contains("csövét"))
    }

    @Test
    fun dontetlen_mondat_es_minden_hang_megvan() {
        val nevek = mutableSetOf("kpo_dontetlen", "kpo_visszaszamlalas", "kpo_kor_nyer", "kpo_kor_veszit",
            "kpo_meccs_nyer", "kpo_meccs_veszit", "kpo_ellenfel_kesz", "kpo_belepett", "kpo_valasztas")
        for (v in data.variants.values) {
            for (el in v.items) {
                val r = KpoRules.round(v, el, el)
                assertEquals(0, r.result); assertTrue(r.text.isNotEmpty())
            }
            nevek += v.soundNames()
        }
        for (n in nevek) assertTrue(n, File("src/main/res/raw/$n.wav").isFile)
        assertEquals(nevek, KpoSoundNames.ALL.toSet())
    }

    @Test
    fun beszolasok_kitoltve() {
        val rnd = Random(1)
        for (k in listOf("nyersz", "vesztesz", "dontetlen", "meccs_nyersz", "meccs_vesztesz")) {
            val s = data.taunt(k, rnd, "gep" to "Robi")
            assertTrue(s.isNotEmpty() && !s.contains("{"))
        }
        for (k in listOf("online_nyersz", "online_vesztesz", "online_dontetlen", "online_meccs_nyersz", "online_meccs_vesztesz")) {
            val s = data.taunt(k, rnd, "ellenfel" to "Józsi")
            assertTrue(s.isNotEmpty() && !s.contains("{"))
        }
    }

    @Test
    fun meccs_celja() {
        for ((n, cel) in listOf(1 to 1, 3 to 2, 5 to 3, 7 to 4)) {
            val m = Match(n)
            assertEquals(cel, m.target)
            repeat(cel - 1) { m.record(1) }
            m.record(0)
            assertFalse(m.over)
            m.record(1)
            assertTrue(m.over && m.won)
        }
    }

    @Test
    fun ravasz_gep_kiismeri_a_megszokast() {
        val g = CleverMachine(Random(7))
        var nyert = 0
        repeat(200) { if (KpoRules.result(g.choose(), 0) == 1) nyert++; g.observe(0) }
        assertTrue("nyert: $nyert", nyert > 120)
    }

    @Test
    fun ravasz_gep_a_korforgast_is() {
        val g = CleverMachine(Random(3))
        var nyert = 0
        for (i in 0 until 300) { val te = i % 3; if (KpoRules.result(g.choose(), te) == 1) nyert++; g.observe(te) }
        assertTrue("nyert: $nyert", nyert > 170)
    }

    // ------------------------------------------------------------- online

    @Test
    fun lenyomat_tesztvektor_azonos_a_pcvel() {
        assertEquals("3f1c5532152925042e2fe3a6d7ad96ac8f8d1881f9287a7eeffc646f30a5c609",
            KpoHash.of(3, "nyuszi", "a1b2c3d4e5f60708"))
    }

    /** Memóriabeli Ably-szoba: mindenki minden üzenetet megkap (a sajátját is). */
    private class Busz {
        val tagok = mutableListOf<KpoOnline>()
        val sor = ArrayDeque<Triple<String, String, JSONObject>>()
        fun kuldo(nev: String): (String, JSONObject) -> Unit = { t, d -> sor.addLast(Triple(t, nev, JSONObject(d.toString()))) }
        fun kezbesit(): Map<KpoOnline, List<KpoEvent>> {
            val ev = tagok.associateWith { mutableListOf<KpoEvent>() }
            while (sor.isNotEmpty()) {
                val (t, ki, d) = sor.removeFirst()
                for (m in tagok) ev.getValue(m) += m.receive(t, ki, JSONObject(d.toString()))
            }
            return ev
        }
    }

    private fun par(valt: String = "rnp", kor: Int = 3): Triple<Busz, KpoOnline, KpoOnline> {
        val b = Busz()
        val host = KpoOnline(data, "Dávid", true, b.kuldo("Dávid"), variantKey = valt, rounds = kor, rnd = Random(1))
        val vendeg = KpoOnline(data, "Józsi", false, b.kuldo("Józsi"), rnd = Random(2))
        b.tagok += host; b.tagok += vendeg
        vendeg.announce()
        assertTrue(KpoEvent.Joined("Józsi") in b.kezbesit().getValue(host))
        assertTrue(host.start())
        assertEquals(listOf(KpoEvent.Started("Dávid", valt, kor)), b.kezbesit().getValue(vendeg))
        return Triple(b, host, vendeg)
    }

    @Test
    fun teljes_online_meccs() {
        val (b, host, vendeg) = par()
        host.choose("nyuszi")
        assertTrue(KpoEvent.OtherReady("Dávid") in b.kezbesit().getValue(vendeg))
        vendeg.choose("repa")
        val ev = b.kezbesit()
        val kh = ev.getValue(host).filterIsInstance<KpoEvent.RoundDone>().single()
        val kv = ev.getValue(vendeg).filterIsInstance<KpoEvent.RoundDone>().single()
        assertEquals(1, kh.result); assertEquals(-1, kv.result)
        assertTrue(kh.text.contains("megeszi"))
        var utolso: Map<KpoOnline, List<KpoEvent>> = emptyMap()
        for ((h, v) in listOf("pisztoly" to "pisztoly", "repa" to "pisztoly")) {
            vendeg.choose(v); host.choose(h); utolso = b.kezbesit()
        }
        assertEquals("vege", host.phase); assertEquals("vege", vendeg.phase)
        assertTrue(KpoEvent.MatchOver(true) in utolso.getValue(host))
        assertTrue(KpoEvent.MatchOver(false) in utolso.getValue(vendeg))
        assertEquals(2 to 0, host.match.me to host.match.other)
        assertEquals(0 to 2, vendeg.match.me to vendeg.match.other)
    }

    @Test
    fun lenyomat_elott_nem_latszik_a_valasztas() {
        val (b, host, _) = par()
        host.choose("pisztoly")
        assertTrue(b.sor.none { it.first == "felfed" })
        assertFalse(b.sor.filter { it.first == "tipp" }.toString().contains("pisztoly"))
    }

    @Test
    fun csalas_eszrevetele() {
        val (b, host, vendeg) = par()
        host.choose("repa"); b.kezbesit()
        vendeg.choose("nyuszi")
        val hamis = b.sor.map { (t, ki, d) ->
            if (t == "felfed" && ki == "Józsi") Triple(t, ki, d.put("valasztas", "pisztoly")) else Triple(t, ki, d)
        }
        b.sor.clear(); b.sor.addAll(hamis)
        assertTrue(KpoEvent.Cheat("Józsi") in b.kezbesit().getValue(host))
        assertEquals(0, host.match.played)
    }

    @Test
    fun foglalt_szoba() {
        val (b, host, _) = par()
        val harmadik = KpoOnline(data, "Laci", false, b.kuldo("Laci"))
        b.tagok += harmadik
        harmadik.announce()
        assertTrue(KpoEvent.Full in b.kezbesit().getValue(harmadik))
        assertEquals("Józsi", host.otherName)
    }

    @Test
    fun visszavago_a_vendeg_keresere() {
        val (b, host, vendeg) = par("kpo", 1)
        host.choose("papir"); vendeg.choose("ko"); b.kezbesit()
        assertEquals("vege", host.phase)
        vendeg.rematch()
        assertTrue(KpoEvent.Started("Dávid", "kpo", 1) in b.kezbesit().getValue(vendeg))
        assertEquals("jatek", host.phase); assertEquals("jatek", vendeg.phase)
        assertEquals(0, host.match.played)
    }

    @Test
    fun kilepes_es_csevej() {
        val (b, host, vendeg) = par()
        host.chat("Hajrá!")
        assertEquals(listOf(KpoEvent.Chat("Dávid", "Hajrá!")), b.kezbesit().getValue(vendeg))
        vendeg.leave()
        assertTrue(KpoEvent.Left("Józsi") in b.kezbesit().getValue(host))
        assertEquals("", host.otherPid)
    }

    /** A PC-s üzenetformátum (a Python kpo.OnlineJatek kimenete) is érthető. */
    @Test
    fun pc_formatumu_start_uzenet() {
        val vendeg = KpoOnline(data, "Józsi", false, { _, _ -> }, pid = "aaaaaaaaaa")
        val pc = JSONObject("""{"valtozat": "rnp", "kor_db": 5,
            "host": {"pid": "bbbbbbbbbb", "nev": "Dávid"},
            "vendeg": {"pid": "aaaaaaaaaa", "nev": "Józsi"}, "pid": "bbbbbbbbbb"}""")
        assertEquals(listOf(KpoEvent.Started("Dávid", "rnp", 5)), vendeg.receive("start", "Dávid", pc))
        assertEquals("rnp", vendeg.variant.key)
    }
}
