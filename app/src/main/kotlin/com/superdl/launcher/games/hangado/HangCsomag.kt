package com.superdl.launcher.games.hangado

import org.json.JSONObject
import java.util.Base64

data class HangCsomag(val tema: Tema, val mintak: List<ByteArray>) {
    companion object {
        fun parse(id: String, text: String): HangCsomag {
            require(id.matches(Regex("hangado-[a-z0-9-]{1,48}")) && text.length <= 4_000_000)
            val obj = JSONObject(text)
            require(obj.getString("id") == id && obj.getString("tipus") == "hangado")
            val cim = obj.getString("nev").trim()
            require(cim.length in 1..64)
            val lista = obj.getJSONArray("hangok")
            require(lista.length() in 2..24)
            val mintak = List(lista.length()) {
                val data = Base64.getDecoder().decode(lista.getString(it))
                require(data.size in 64..300000 && String(data,0,4,Charsets.US_ASCII) == "OggS")
                require(String(data,29,6,Charsets.US_ASCII) == "vorbis")
                data
            }
            return HangCsomag(Tema(cim, mintak.indices.map { "$id-$it" }, id), mintak)
        }
    }
}
