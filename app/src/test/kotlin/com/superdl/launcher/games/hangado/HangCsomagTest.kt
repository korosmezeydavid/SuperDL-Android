package com.superdl.launcher.games.hangado

import com.superdl.launcher.catalog.CatalogCategory
import com.superdl.launcher.catalog.ModuleType
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class HangCsomagTest {
    private val id = "hangado-proba"
    private val ogg = Base64.getEncoder().encodeToString(ByteArray(80).also {
        "OggS".toByteArray().copyInto(it)
        "vorbis".toByteArray().copyInto(it,29)
    })
    private fun json(sound: String) = """{"id":"$id","nev":"Próba","tipus":"hangado","hangok":["$sound","$ogg"]}"""

    @Test fun katalogus() {
        assertEquals(CatalogCategory.GAMES,CatalogCategory.of(ModuleType.fromKey("hangado")))
        val pack = HangCsomag.parse(id,json(ogg))
        assertEquals(2,pack.mintak.size)
        assertEquals(id,pack.tema.modul)
        assertEquals("Próba",pack.tema.cim)
    }

    @Test fun hibasAdat() {
        assertTrue(runCatching { HangCsomag.parse(id,json("AA==")) }.isFailure)
        assertTrue(runCatching { HangCsomag.parse("hangado-mas",json(ogg)) }.isFailure)
        assertTrue(runCatching { HangCsomag.parse(id,json(ogg).replace("hangado-proba","../idegen")) }.isFailure)
    }
}
