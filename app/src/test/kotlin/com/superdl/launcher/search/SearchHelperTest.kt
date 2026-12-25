package com.superdl.launcher.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Internet kereső: „nincs találat" és „nem engedtek be" két külön dolog.
 *
 * MIÉRT (Dávid, 2026-09-30): „bemondtam a kulcsszót, kidobott a menübe". A
 * DuckDuckGo robot-ellenőrzést kért, a program „nincs találat"-ot mondott.
 */
class SearchHelperTest {

    private val ddgHtml = """
        <div class="result">
          <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fpelda.hu%2Fcikk&rut=x">Példa <b>cikk</b></a>
          <a class="result__snippet" href="x">Ez egy &quot;rövid&quot; kivonat.</a>
        </div>
        <div class="result">
          <a rel="nofollow" class="result__a" href="https://masik.hu/">Másik oldal</a>
          <a class="result__snippet" href="y">Második kivonat</a>
        </div>
    """.trimIndent()

    private val liteHtml = """
        <table>
          <tr><td>1.</td><td><a rel="nofollow" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Flite.hu%2F&amp;rut=abc" class='result-link'>Lite találat</a></td></tr>
          <tr><td></td><td class='result-snippet'>A lite <b>kivonata</b></td></tr>
          <tr><td>2.</td><td><a rel="nofollow" href="https://kettes.hu/" class='result-link'>Második lite</a></td></tr>
          <tr><td></td><td class='result-snippet'>Második kivonat</td></tr>
        </table>
    """.trimIndent()

    private val challengeBody =
        "<div class=\"anomaly-modal__title\">Unfortunately, bots use DuckDuckGo too.</div>"

    private val wikiHit = listOf(SearchResult("Budapest", "Magyarország fővárosa", "https://hu.wikipedia.org/wiki/Budapest"))

    // ── classify ────────────────────────────────────────────────────────────

    @Test
    fun classify_202_is_challenge() {
        assertEquals(SearchHelper.Kind.CHALLENGE, SearchHelper.classify(SearchHelper.Valasz(202, "")))
    }

    @Test
    fun classify_bots_text_is_challenge_even_with_200() {
        assertEquals(SearchHelper.Kind.CHALLENGE, SearchHelper.classify(SearchHelper.Valasz(200, challengeBody)))
    }

    @Test
    fun classify_exception_is_error() {
        assertEquals(
            SearchHelper.Kind.ERROR,
            SearchHelper.classify(SearchHelper.Valasz(0, "", "UnknownHostException"))
        )
    }

    @Test
    fun classify_500_is_error_and_blank_200_is_empty() {
        assertEquals(SearchHelper.Kind.ERROR, SearchHelper.classify(SearchHelper.Valasz(500, "x")))
        assertEquals(SearchHelper.Kind.EMPTY, SearchHelper.classify(SearchHelper.Valasz(200, "  ")))
        assertEquals(SearchHelper.Kind.OK, SearchHelper.classify(SearchHelper.Valasz(200, ddgHtml)))
    }

    // ── parse ───────────────────────────────────────────────────────────────

    @Test
    fun parse_html_decodes_redirect_and_cleans_text() {
        val r = SearchHelper.parseDuckDuckGoHtml(ddgHtml)
        assertEquals(2, r.size)
        assertEquals("Példa cikk", r[0].title)
        assertEquals("https://pelda.hu/cikk", r[0].url)
        assertEquals("Ez egy \"rövid\" kivonat.", r[0].snippet)
        assertEquals("https://masik.hu/", r[1].url)
    }

    @Test
    fun parse_lite_single_quotes_and_amp() {
        val r = SearchHelper.parseLiteHtml(liteHtml)
        assertEquals(2, r.size)
        assertEquals("Lite találat", r[0].title)
        assertEquals("https://lite.hu/", r[0].url)
        assertEquals("A lite kivonata", r[0].snippet)
        assertEquals("Második lite", r[1].title)
        assertEquals("https://kettes.hu/", r[1].url)
    }

    // ── searchOutcome, cserélt hálózattal ───────────────────────────────────

    private fun run(
        answers: List<SearchHelper.Valasz>,
        wiki: List<SearchResult> = emptyList(),
        wikiThrows: Boolean = false
    ): Pair<SearchHelper.Outcome, List<String>> {
        val calls = mutableListOf<String>()
        val it = answers.iterator()
        val outcome = SearchHelper.searchOutcome(
            "budapest",
            fetch = { endpoint, _ -> calls.add(endpoint); it.next() },
            wiki = { if (wikiThrows) throw RuntimeException("nincs net") else wiki },
            sleep = { }
        )
        return outcome to calls
    }

    private val ok = SearchHelper.Valasz(200, "")
    private val challenge = SearchHelper.Valasz(202, challengeBody)
    private val error = SearchHelper.Valasz(0, "", "UnknownHostException")

    @Test
    fun first_ok_is_found_duckduckgo() {
        val (o, calls) = run(listOf(SearchHelper.Valasz(200, ddgHtml)))
        assertTrue(o is SearchHelper.Outcome.Found)
        assertEquals(SearchHelper.SOURCE_DUCKDUCKGO, (o as SearchHelper.Outcome.Found).source)
        assertEquals(1, calls.size)
    }

    @Test
    fun challenge_then_lite_ok_is_found() {
        val (o, calls) = run(listOf(challenge, challenge, SearchHelper.Valasz(200, liteHtml)))
        assertTrue(o is SearchHelper.Outcome.Found)
        assertEquals(
            listOf(SearchHelper.HTML_ENDPOINT, SearchHelper.HTML_ENDPOINT, SearchHelper.LITE_ENDPOINT),
            calls
        )
    }

    @Test
    fun three_challenges_and_no_wiki_is_blocked() {
        val (o, _) = run(listOf(challenge, challenge, challenge))
        assertEquals(SearchHelper.Outcome.Blocked, o)
    }

    @Test
    fun three_challenges_with_wiki_hit_is_found_wikipedia() {
        val (o, _) = run(listOf(challenge, challenge, challenge), wiki = wikiHit)
        assertEquals(SearchHelper.Outcome.Found(wikiHit, SearchHelper.SOURCE_WIKIPEDIA), o)
        assertEquals(
            "A webes kereső most nem engedett be, ezért a Wikipédián kerestem.",
            SearchHelper.introMessage(o)
        )
    }

    @Test
    fun three_errors_is_offline_even_if_wiki_throws() {
        val (o, _) = run(listOf(error, error, error), wikiThrows = true)
        assertTrue(o is SearchHelper.Outcome.Offline)
        assertEquals(
            "Nincs internetkapcsolat, vagy a kereső nem érhető el.",
            SearchHelper.failureMessage(o, "budapest")
        )
    }

    @Test
    fun ok_but_empty_is_empty_and_stops() {
        val (o, calls) = run(listOf(ok))
        assertEquals(SearchHelper.Outcome.Empty, o)
        assertEquals(1, calls.size)
        assertEquals("Nem találtam eredményt: budapest.", SearchHelper.failureMessage(o, "budapest"))
    }

    @Test
    fun blocked_message_says_not_the_phone() {
        val msg = SearchHelper.failureMessage(SearchHelper.Outcome.Blocked, "x")!!
        assertTrue(msg.contains("robot-ellenőrzést"))
        assertTrue(msg.contains("nem a telefon hibája"))
        assertNull(SearchHelper.introMessage(SearchHelper.Outcome.Blocked))
    }

    // ── Wikipédia-tartalék feldolgozása ─────────────────────────────────────

    @Test
    fun wikipedia_search_json_to_results() {
        val json = """{"query":{"search":[
            {"title":"Nyugati pályaudvar","snippet":"a <span class=\"searchmatch\">Nyugati</span> &quot;pu&quot;"},
            {"title":"","snippet":"üres cím kimarad"}
        ]}}"""
        val r = WikipediaHelper.parseSearchResults(json)
        assertEquals(1, r.size)
        assertEquals("Nyugati pályaudvar", r[0].title)
        assertEquals("a Nyugati \"pu\"", r[0].snippet)
        assertEquals("https://hu.wikipedia.org/wiki/Nyugati_p%C3%A1lyaudvar", r[0].url)
    }
}
