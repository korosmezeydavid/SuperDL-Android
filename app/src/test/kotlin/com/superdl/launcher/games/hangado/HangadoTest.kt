package com.superdl.launcher.games.hangado

import org.junit.Assert.*
import org.junit.Test

class HangadoTest {
    @Test fun mindenHangEgyszerEsNincsIsmetles() {
        for (tema in Tema.values()) {
            val sor = HangSor(tema)
            val hangok = List(tema.hangok.size * 100) { sor.kovetkezo() }
            assertTrue(hangok.zipWithNext().none { it.first == it.second })
            hangok.chunked(tema.hangok.size).forEach { assertEquals(tema.hangok.toSet(), it.toSet()) }
        }
    }

    @Test fun mindketIranyMindharomTengelyen() {
        for (i in 0..2) for (irany in listOf(-1f, 1f)) {
            val m = Lendulet()
            val v = floatArrayOf(0f,0f,9.81f)
            assertEquals(0f,m.mer(0,false,v),0f)
            v[i] += irany * 4f
            assertTrue(m.mer(100,false,v)>0)
            assertTrue(m.mer(500,true,FloatArray(3){ if (it==i) irany else 0f })>0)
        }
    }

    @Test fun nyugalomEsKettosErzekeles() {
        val m = Lendulet()
        repeat(100) {
            assertEquals(0f,m.mer(it.toLong(),false,floatArrayOf(.02f,9.8f,0f)),0f)
        }
        assertTrue(m.mer(110,true,floatArrayOf(3f,0f,0f))>0)
        assertEquals(0f,m.mer(120,false,floatArrayOf(7f,9.8f,0f)),0f)
        assertTrue(m.mer(280,true,floatArrayOf(-3f,0f,0f))>0)
    }
}
