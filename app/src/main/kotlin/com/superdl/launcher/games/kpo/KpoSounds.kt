package com.superdl.launcher.games.kpo

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import com.superdl.launcher.R
import com.superdl.launcher.feedback.AlertSoundSettingsStore

/**
 * A Kő-papír-olló hangjai. Kenney.nl (CC0) + saját szintézis – lásd
 * dokumentumok/kpo-hangok-forras.txt. Az R.raw-hivatkozások szándékosan
 * kiírva: a kiadási csomag kiszórja a nem hivatkozott erőforrásokat.
 */
class KpoSounds(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val pool = SoundPool.Builder().setMaxStreams(4)
        .setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        .build()
    private val ids = HashMap<String, Int>()

    init {
        val res = mapOf(
            "kpo_ko_utes" to R.raw.kpo_ko_utes,
            "kpo_papir_utes" to R.raw.kpo_papir_utes,
            "kpo_ollo_utes" to R.raw.kpo_ollo_utes,
            "rnp_nyuszi_utes" to R.raw.rnp_nyuszi_utes,
            "rnp_pisztoly_utes" to R.raw.rnp_pisztoly_utes,
            "rnp_repa_utes" to R.raw.rnp_repa_utes,
            "kpo_dontetlen" to R.raw.kpo_dontetlen,
            "kpo_visszaszamlalas" to R.raw.kpo_visszaszamlalas,
            "kpo_kor_nyer" to R.raw.kpo_kor_nyer,
            "kpo_kor_veszit" to R.raw.kpo_kor_veszit,
            "kpo_meccs_nyer" to R.raw.kpo_meccs_nyer,
            "kpo_meccs_veszit" to R.raw.kpo_meccs_veszit,
            "kpo_ellenfel_kesz" to R.raw.kpo_ellenfel_kesz,
            "kpo_belepett" to R.raw.kpo_belepett,
            "kpo_valasztas" to R.raw.kpo_valasztas
        )
        for ((n, r) in res) {
            try { ids[n] = pool.load(app, r, 1) } catch (_: Exception) { }
        }
    }

    fun play(name: String) {
        if (name.isEmpty()) return
        try { if (AlertSoundSettingsStore.isSilentMode(app)) return } catch (_: Throwable) { }
        val id = ids[name] ?: return
        try { pool.play(id, 1f, 1f, 1, 0, 1f) } catch (_: Exception) { }
    }

    fun later(ms: Long, name: String) { main.postDelayed({ play(name) }, ms) }

    fun release() {
        main.removeCallbacksAndMessages(null)
        try { pool.release() } catch (_: Exception) { }
    }
}
