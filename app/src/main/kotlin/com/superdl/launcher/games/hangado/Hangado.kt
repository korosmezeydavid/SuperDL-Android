package com.superdl.launcher.games.hangado

import kotlin.math.sqrt

data class Tema(val cim: String, val hangok: List<String>, val modul: String? = null) {
    companion object {
        val SZILVESZTER = Tema("Szilveszter", listOf("durr1","durr2","durr3","tuzijatek","robbanas","trombita","pezsgo","uj","buek"))
        val TUZ = Tema("Tűzijáték", listOf("tuzijatek","durr1","robbanas","durr2","durr3"))
        val BULI = Tema("Koccintás", listOf("pezsgo","trombita","uj","buek"))
        fun values() = listOf(SZILVESZTER, TUZ, BULI)
    }
}

class HangSor(private val tema: Tema) {
    private val marad = mutableListOf<String>()
    private var elozo = ""
    fun kovetkezo(): String {
        if (marad.isEmpty()) {
            marad.addAll(tema.hangok.shuffled())
            if (marad.last() == elozo) marad.add(0, marad.removeAt(marad.lastIndex))
        }
        return marad.removeAt(marad.lastIndex).also { elozo = it }
    }
}

// Közös időkapu, így egyetlen lendítés két érzékelővel sem duplázódik meg.
class Lendulet {
    private var kovetkezo = 0L
    private var alap: FloatArray? = null
    fun mer(ms: Long, gyro: Boolean, v: FloatArray): Float {
        val g = if (gyro) null else alap ?: v.copyOf().also { alap = it }
        var osszeg = 0f
        for (i in 0..2) {
            val d = v[i] - (g?.get(i) ?: 0f)
            if (g != null) g[i] += d * 0.15f
            osszeg += d*d
        }
        val ero = sqrt(osszeg) / (if (gyro) 0.85f else 2.8f)
        if (ero < 1f || ms < kovetkezo) return 0f
        kovetkezo = ms + if (ero >= 2.4f) 155L else 285L
        return ero
    }
}
