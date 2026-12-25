package com.superdl.launcher.podcast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Mezei Géza, 2026-09-30: az adás lejátszható volt, letölteni mégsem
 * lehetett. Az Android HttpURLConnection-je nem lép át http és https között,
 * ezért az átirányításokat most a program maga követi – ezt fedi ez a teszt.
 */
class PodcastAtiranyitasTest {

    @Test
    fun httpbolHttpsreIsTovabbmegy() {
        assertEquals(
            "https://cdn.example.com/adas.mp3",
            PodcastDownloadHelper.kovetkezoCim(
                "http://feed.example.com/e/1.mp3", 302, "https://cdn.example.com/adas.mp3"
            )
        )
    }

    /**
     * Géza műsora (Hobby Rádió, Gépház – https://gephaz.hobbyradio.hu/feed/):
     * a feedben http-s cím áll, a szerver 301-gyel ugyanarra a https-címre küld.
     * 2026-09-30-án élőben mérve: 301 → 200 audio/mpeg.
     */
    @Test
    fun gephazHttpbolHttpsre301() {
        assertEquals(
            "https://gephaz.hobbyradio.hu/archiv/26_09_25.mp3",
            PodcastDownloadHelper.kovetkezoCim(
                "http://gephaz.hobbyradio.hu/archiv/26_09_25.mp3", 301,
                "https://gephaz.hobbyradio.hu/archiv/26_09_25.mp3"
            )
        )
    }

    @Test
    fun httpsbolHttpreIsTovabbmegy() {
        assertEquals(
            "http://regi.example.com/a.mp3",
            PodcastDownloadHelper.kovetkezoCim(
                "https://dts.podtrac.com/redirect.mp3/x", 301, "http://regi.example.com/a.mp3"
            )
        )
    }

    @Test
    fun relativCimetFeloldja() {
        assertEquals(
            "https://media.example.com/uj/b.mp3",
            PodcastDownloadHelper.kovetkezoCim(
                "https://media.example.com/regi/a.mp3", 307, "/uj/b.mp3"
            )
        )
    }

    @Test
    fun nemAtiranyitasNemLep() {
        assertNull(PodcastDownloadHelper.kovetkezoCim("https://a.hu/x.mp3", 200, "https://b.hu"))
        assertNull(PodcastDownloadHelper.kovetkezoCim("https://a.hu/x.mp3", 404, null))
        assertNull(PodcastDownloadHelper.kovetkezoCim("https://a.hu/x.mp3", 302, null))
        assertNull(PodcastDownloadHelper.kovetkezoCim("https://a.hu/x.mp3", 302, "  "))
    }

    @Test
    fun idegenProtokollraNemLep() {
        assertNull(PodcastDownloadHelper.kovetkezoCim("https://a.hu/x.mp3", 302, "file:///sdcard/x"))
        assertNull(PodcastDownloadHelper.kovetkezoCim("https://a.hu/x.mp3", 302, "ftp://a.hu/x.mp3"))
    }

    @Test
    fun taroloHibatFelismer() {
        assertEquals("IRAS", PodcastDownloadHelper.hibaFajta("HALO", "write failed: ENOSPC (No space left on device)"))
        assertEquals("IRAS", PodcastDownloadHelper.hibaFajta("HALO", "open failed: EACCES (Permission denied)"))
        assertEquals("HALO", PodcastDownloadHelper.hibaFajta("HALO", "unexpected end of stream"))
        assertEquals("IRAS", PodcastDownloadHelper.hibaFajta("IRAS", null))
    }
}
