package com.superdl.launcher.search

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Internet kereső (DuckDuckGo), Wikipédia-tartalékkal.
 *
 * MIÉRT ÍGY (Dávid hibajelentése, 2026-09-30): „bemondtam a kulcsszót, kidobott
 * a menübe". A DuckDuckGo időnként robot-ellenőrzést kér (HTTP 202, „bots use
 * DuckDuckGo too"), mobilhálózatról gyakrabban. A régi kód ezt – és minden
 * hálózati hibát – „nincs találat"-nak vette, és kilépett. Vakon a különbség
 * a program szavahihetősége: „nincs találat" és „nem engedtek be" két külön
 * mondat. Ezért a kereső most megmondja, mi történt, és ha a DuckDuckGo nem
 * enged be, a Wikipédián keres.
 */
object SearchHelper {

    private const val TAG = "SearchHelper"
    private const val TIMEOUT_MS = 15_000
    private const val MAX_RESULTS = 8
    private const val USER_AGENT = "SuperDL/1.31 (Android; accessibility)"

    const val HTML_ENDPOINT = "https://html.duckduckgo.com/html/"
    const val LITE_ENDPOINT = "https://lite.duckduckgo.com/lite/"

    const val SOURCE_DUCKDUCKGO = "duckduckgo"
    const val SOURCE_WIKIPEDIA = "wikipedia"

    /** Egy HTTP-próba eredménye. [error] nem null, ha kivétel történt. */
    data class Valasz(val code: Int, val body: String, val error: String? = null)

    enum class Kind { OK, CHALLENGE, ERROR, EMPTY }

    sealed class Outcome {
        data class Found(val results: List<SearchResult>, val source: String) : Outcome()
        object Empty : Outcome()
        object Blocked : Outcome()
        data class Offline(val reason: String) : Outcome()
    }

    /** Régi felület: csak a találatok (ha nem volt, üres lista). */
    fun search(query: String): List<SearchResult> =
        (searchOutcome(query) as? Outcome.Found)?.results.orEmpty()

    /**
     * A keresés teljes kimenetele.
     *
     * Sorrend: html POST → 1,5 mp → html POST újra → 0,8 mp → lite POST.
     * Ha a DuckDuckGo válaszolt, de nincs találat: Empty (ilyenkor nem
     * keresünk tovább – az tényleg „nincs találat").
     * Ha ellenőrzést kért vagy nem volt elérhető: Wikipédia; ha az sem ad
     * semmit, Blocked (volt ellenőrzés) vagy Offline (csak hiba volt).
     */
    fun searchOutcome(
        query: String,
        fetch: (endpoint: String, query: String) -> Valasz = ::httpPost,
        wiki: (String) -> List<SearchResult> = { WikipediaHelper.searchResults(it, 5) },
        sleep: (Long) -> Unit = { Thread.sleep(it) }
    ): Outcome {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return Outcome.Empty

        val attempts = listOf(
            HTML_ENDPOINT to 0L,
            HTML_ENDPOINT to 1_500L,
            LITE_ENDPOINT to 800L
        )
        var sawChallenge = false
        var lastError: String? = null

        for ((endpoint, pause) in attempts) {
            if (pause > 0) sleep(pause)
            val valasz = fetch(endpoint, trimmed)
            when (classify(valasz)) {
                Kind.OK -> {
                    val results = if (endpoint == LITE_ENDPOINT) parseLiteHtml(valasz.body)
                    else parseDuckDuckGoHtml(valasz.body)
                    if (results.isNotEmpty()) return Outcome.Found(results, SOURCE_DUCKDUCKGO)
                    if (!sawChallenge) return Outcome.Empty
                }
                Kind.EMPTY -> if (!sawChallenge) return Outcome.Empty
                Kind.CHALLENGE -> {
                    sawChallenge = true
                    naplo("DuckDuckGo robot-ellenőrzés ($endpoint, HTTP ${valasz.code})")
                }
                Kind.ERROR -> {
                    lastError = valasz.error ?: "HTTP ${valasz.code}"
                    naplo("DuckDuckGo hiba ($endpoint): $lastError")
                }
            }
        }

        val wikiResults = try {
            wiki(trimmed)
        } catch (e: Throwable) {
            naplo("Wikipédia-tartalék hiba: ${e.message}")
            emptyList()
        }
        if (wikiResults.isNotEmpty()) return Outcome.Found(wikiResults, SOURCE_WIKIPEDIA)
        return when {
            sawChallenge -> Outcome.Blocked
            lastError != null -> Outcome.Offline(lastError)
            else -> Outcome.Empty
        }
    }

    fun classify(valasz: Valasz): Kind {
        if (valasz.error != null) return Kind.ERROR
        val body = valasz.body
        if (valasz.code == 202 ||
            body.contains("bots use DuckDuckGo", ignoreCase = true) ||
            body.contains("anomaly-modal", ignoreCase = true)
        ) return Kind.CHALLENGE
        if (valasz.code !in 200..299) return Kind.ERROR
        if (body.isBlank()) return Kind.EMPTY
        return Kind.OK
    }

    /** Ha a keresés nem hozott listát: a kimondandó mondat. Találatnál null. */
    fun failureMessage(outcome: Outcome, query: String): String? = when (outcome) {
        is Outcome.Found -> null
        Outcome.Empty -> "Nem találtam eredményt: $query."
        Outcome.Blocked ->
            "A keresőoldal most nem engedett be, robot-ellenőrzést kér. Ez nem a telefon hibája – próbáld pár perc múlva újra."
        is Outcome.Offline -> "Nincs internetkapcsolat, vagy a kereső nem érhető el."
    }

    /** Találatnál a lista előtt elhangzó mondat (csak a Wikipédia-tartaléknál). */
    fun introMessage(outcome: Outcome): String? =
        if (outcome is Outcome.Found && outcome.source == SOURCE_WIKIPEDIA)
            "A webes kereső most nem engedett be, ezért a Wikipédián kerestem."
        else null

    /** Rövid leírás a hibajelentéshez (a keresett szöveg nélkül). */
    fun describe(outcome: Outcome): String = when (outcome) {
        is Outcome.Found ->
            if (outcome.source == SOURCE_WIKIPEDIA)
                "a DuckDuckGo nem engedett be, Wikipédia-tartalék: ${outcome.results.size} találat"
            else "DuckDuckGo: ${outcome.results.size} találat"
        Outcome.Empty -> "nincs találat"
        Outcome.Blocked -> "a DuckDuckGo robot-ellenőrzést kért, a Wikipédián sem volt találat"
        is Outcome.Offline -> "nem érhető el (${outcome.reason})"
    }

    private fun httpPost(endpoint: String, query: String): Valasz = try {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        val body = "q=${ArticleTextExtractor.encodeQuery(query)}&b="
        connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        Valasz(code, text)
    } catch (e: Exception) {
        Valasz(0, "", e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
    }

    /** android.util.Log az egységtesztben nincs – ott ne dőljön el tőle semmi. */
    private fun naplo(message: String) {
        try {
            Log.w(TAG, message)
        } catch (_: Throwable) {
        }
    }

    fun parseDuckDuckGoHtml(html: String): List<SearchResult> {
        if (html.isBlank()) return emptyList()
        val results = mutableListOf<SearchResult>()
        val linkPattern = Regex(
            """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        val snippetPattern = Regex(
            """<a[^>]*class="[^"]*result__snippet[^"]*"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        val links = linkPattern.findAll(html).toList()
        val snippets = snippetPattern.findAll(html).map { cleanHtml(it.groupValues[1]) }.toList()
        links.forEachIndexed { index, match ->
            if (results.size >= MAX_RESULTS) return@forEachIndexed
            val rawUrl = decodeDuckDuckGoRedirect(match.groupValues[1])
            val title = cleanHtml(match.groupValues[2])
            if (title.isBlank() || rawUrl.isBlank()) return@forEachIndexed
            val snippet = snippets.getOrNull(index).orEmpty()
            results.add(SearchResult(title, snippet, rawUrl))
        }
        if (results.isNotEmpty()) return results

        // Fallback: generic result links
        val fallback = Regex(
            """<a[^>]*class="[^"]*result[^"]*"[^>]*href="(https?://[^"]+)"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        fallback.findAll(html).forEach { match ->
            if (results.size >= MAX_RESULTS) return@forEach
            val title = cleanHtml(match.groupValues[2])
            val url = match.groupValues[1]
            if (title.isNotBlank() && !url.contains("duckduckgo.com")) {
                results.add(SearchResult(title, "", url))
            }
        }
        return results
    }

    /** A lite.duckduckgo.com lapja: `a.result-link` + `td.result-snippet`, bármilyen idézőjellel. */
    fun parseLiteHtml(html: String): List<SearchResult> {
        if (html.isBlank()) return emptyList()
        val anchor = Regex("""<a\b([^>]*)>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        val linkClass = Regex("""class\s*=\s*['"][^'"]*result-link[^'"]*['"]""", RegexOption.IGNORE_CASE)
        val href = Regex("""href\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
        val snippetPattern = Regex(
            """<td[^>]*class\s*=\s*['"][^'"]*result-snippet[^'"]*['"][^>]*>([\s\S]*?)</td>""",
            RegexOption.IGNORE_CASE
        )
        val snippets = snippetPattern.findAll(html).map { cleanHtml(it.groupValues[1]) }.toList()
        val results = mutableListOf<SearchResult>()
        anchor.findAll(html).filter { linkClass.containsMatchIn(it.groupValues[1]) }
            .forEachIndexed { index, match ->
                if (results.size >= MAX_RESULTS) return@forEachIndexed
                val rawHref = href.find(match.groupValues[1])?.groupValues?.get(1).orEmpty()
                val url = decodeDuckDuckGoRedirect(rawHref.replace("&amp;", "&"))
                val title = cleanHtml(match.groupValues[2])
                if (title.isBlank() || url.isBlank()) return@forEachIndexed
                results.add(SearchResult(title, snippets.getOrNull(index).orEmpty(), url))
            }
        return results
    }

    private fun decodeDuckDuckGoRedirect(href: String): String {
        val trimmed = href.trim()
        val uddg = Regex("uddg=([^&]+)").find(trimmed)?.groupValues?.getOrNull(1)
        if (uddg != null) {
            return try {
                java.net.URLDecoder.decode(uddg, StandardCharsets.UTF_8.name())
            } catch (_: Exception) {
                uddg
            }
        }
        if (trimmed.startsWith("//")) return "https:$trimmed"
        return trimmed
    }

    private fun cleanHtml(raw: String): String =
        raw.replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", " és ")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()
}
