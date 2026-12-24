package eu.kanade.tachiyomi.animeextension.de.serienstream

import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.streamtapeextractor.StreamTapeExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.parallelFlatMapBlocking
import okhttp3.CacheControl
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class Serienstream :
    ParsedAnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "Serienstream"

    override val baseUrl = "https://serienstream.to"

    override val lang = "de"

    override val supportsLatest = true

    private val preferences by getPreferencesLazy()

    override val client = network.client.newBuilder()
        .addInterceptor(DdosGuardInterceptor(network.client))
        .build()

    // ===== POPULAR ANIME =====
    // Site redesign (2026): cards are now `a.show-card` (no more h3 title, no
    // `div.seriesListContainer`); the title lives in the `<img alt>` and the
    // image is lazy-loaded via `data-src` (eager cards just use `src`).
    override fun popularAnimeSelector(): String = "a.show-card"

    override fun popularAnimeNextPageSelector(): String? = null

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/beliebte-serien")

    override fun popularAnimeParse(response: Response): AnimesPage = super.popularAnimeParse(response).withoutRepeats()

    // A series can be listed several times, also with links to different seasons.
    private fun AnimesPage.withoutRepeats() = AnimesPage(animes.distinctBy { it.url.substringBefore("/staffel-") }, hasNextPage)

    override fun popularAnimeFromElement(element: Element): SAnime {
        val anime = SAnime.create()
        anime.url = element.attr("href")
        val img = element.selectFirst("img")!!
        anime.thumbnail_url = baseUrl + img.attr("data-src").ifBlank { img.attr("src") }
        anime.title = img.attr("alt")
        return anime
    }

    // ===== LATEST ANIME =====
    // `/neu` is gone; the equivalent page is now `/neue-episoden`, a flat table
    // of recently added episodes (date/day/series/season/episode/language),
    // with no thumbnail per row.
    override fun latestUpdatesSelector(): String = "table.new-episodes-table tbody tr"

    override fun latestUpdatesNextPageSelector(): String? = null

    override fun latestUpdatesRequest(page: Int): Request = GET("$baseUrl/neue-episoden")

    override fun latestUpdatesParse(response: Response): AnimesPage = super.latestUpdatesParse(response).withoutRepeats()

    override fun latestUpdatesFromElement(element: Element): SAnime {
        val anime = SAnime.create()
        val linkElement = element.selectFirst("td a")!!
        anime.url = linkElement.attr("href").substringBefore("/staffel-")
        anime.title = linkElement.text()
        return anime
    }

    // ===== SEARCH =====
    // The site's own search page has covers and pages; `/api/search/suggest`
    // stops at 10 names without covers.
    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        if (query.isBlank()) return popularAnimeRequest(page)

        val url = "$baseUrl/suche".toHttpUrl().newBuilder()
            .addQueryParameter("term", query.trim())
            .apply { if (page > 1) addQueryParameter("page", page.toString()) }
            .build()
        return GET(url, headers)
    }

    // Every result is listed twice (in the "all" and in the "shows" tab).
    override fun searchAnimeSelector() = "div.results-group[data-group=shows] a.show-cover"

    override fun searchAnimeNextPageSelector() = "a.page-link[rel=next]"

    override fun searchAnimeParse(response: Response): AnimesPage = when {
        response.request.url.encodedPath.endsWith("/suche") -> super.searchAnimeParse(response)
        else -> popularAnimeParse(response)
    }

    override fun searchAnimeFromElement(element: Element) = popularAnimeFromElement(element)

    // ===== ANIME DETAILS =====
    override fun animeDetailsParse(document: Document): SAnime {
        val anime = SAnime.create()
        // Site redesign (2026): no more `div.series-title`/`div.seriesCoverBox`/
        // `div.genres`/`p.seri_des`/`div.cast` - replaced by a plain `<h1>`, a
        // `div.show-cover-mobile img[data-src]`, `<li class="series-group">`
        // label/value pairs (Regisseur/Produzent/Besetzung/Land/Genre), and a
        // `div.series-description span.description-text`.
        anime.title = document.selectFirst("h1")!!.text()
        document.selectFirst("div.show-cover-mobile img")?.let {
            anime.thumbnail_url = baseUrl + it.attr("data-src")
        }
        anime.genre = document.select("li.series-group:contains(Genre:) a").joinToString { it.text() }
        anime.description = document.selectFirst("div.series-description span.description-text")?.text()
        document.selectFirst("li.series-group:contains(Produzent:)")?.let {
            anime.author = it.select("a").joinToString { a -> a.text() }
        }
        anime.status = document.selectFirst("h1 + p.text-muted")?.text().orEmpty().let {
            when {
                ONGOING_REGEX.containsMatchIn(it) -> SAnime.ONGOING
                COMPLETED_REGEX.containsMatchIn(it) -> SAnime.COMPLETED
                else -> SAnime.UNKNOWN
            }
        }
        return anime
    }

    // ===== EPISODE =====
    // The old `#stream > ul` season nav + `table.seasonEpisodesList` are gone.
    // Seasons are now listed as `#season-nav a[data-season-pill]`, and each
    // season page lists its episodes as `tr.episode-row` (number in
    // `th.episode-number-cell`, German title in `strong.episode-title-ger`,
    // and the episode URL only available via the row's `onclick` handler,
    // e.g. onclick="window.location='/serie/all-american/staffel-1/episode-1'").
    override fun episodeListSelector() = throw UnsupportedOperationException()

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()
        // The series page already lists the episodes of one season.
        val shownSeason = document.selectFirst("tr.episode-row")?.episodeUrl()?.substringBefore("/episode-")

        return document.select("#season-nav a[data-season-pill]").parallelFlatMapBlocking { season ->
            val seasonPage = when (season.attr("href")) {
                shownSeason -> document
                else -> client.newCall(GET(season.absUrl("href"), headers)).awaitSuccess().asJsoup()
            }
            seasonPage.select("tr.episode-row").map { episodeFromRow(it, season.attr("data-season-pill")) }
        }.reversed()
    }

    private fun Element.episodeUrl() = attr("onclick").substringAfter("'").substringBefore("'")

    override fun episodeFromElement(element: Element): SEpisode = throw UnsupportedOperationException()

    private fun episodeFromRow(element: Element, seasonNum: String): SEpisode {
        val episode = SEpisode.create()
        episode.url = element.episodeUrl()
        val num = element.selectFirst("th.episode-number-cell")?.text()?.toFloatOrNull() ?: 0f
        episode.episode_number = num
        val title = element.selectFirst("strong.episode-title-ger")?.text().orEmpty()
            .ifEmpty { element.selectFirst("span.episode-title-eng")?.text().orEmpty() }
        episode.name = "Staffel $seasonNum Folge ${num.toInt()}" + if (title.isEmpty()) "" else " : $title"
        return episode
    }

    // ===== VIDEO SOURCES =====
    override fun videoListSelector() = throw UnsupportedOperationException()

    // The play links carry tokens tied to the current session, so neither the
    // episode page nor the links may come from the cache.
    override fun videoListRequest(episode: SEpisode): Request = GET(baseUrl + episode.url, headers, CacheControl.FORCE_NETWORK)

    // `div.hosterSiteVideo ul.row li` is gone; every player is now a
    // `button[data-play-url]` with the provider and the language as attributes.
    override fun videoListParse(response: Response): List<Video> {
        val episodeUrl = response.request.url.toString()
        val document = response.asJsoup()
        val hosterSelection = preferences.getStringSet(SConstants.HOSTER_SELECTION, null)
            ?: SConstants.HOSTER_NAMES.toSet()

        val buttons = document.select("button[data-play-url]")
        if (buttons.isEmpty()) throw Exception("Für diese Folge gibt es noch keinen Player")

        val players = mutableListOf<Player>()
        for (button in buttons) {
            val provider = button.attr("data-provider-name")
            val namedHoster = SConstants.HOSTER_NAMES.firstOrNull { provider.contains(it, true) }
            if (namedHoster != null && namedHoster !in hosterSelection) continue

            val url = resolvePlayUrl(button.absUrl("data-play-url"), episodeUrl) ?: continue
            if (url.host == baseUrl.toHttpUrl().host) {
                // The site wants its player check passed first, which only the WebView can do.
                if (players.isNotEmpty()) break
                throw Exception("Sicherheitsabfrage nötig: Episode in WebView öffnen, die Abfrage bestätigen und es erneut versuchen")
            }

            val hoster = namedHoster ?: hosterFromHost(url.host) ?: continue
            if (hoster !in hosterSelection) continue
            val language = getlanguage(button.attr("data-language-id")) ?: button.attr("data-language-label")
            players.add(Player(hoster, language, url.toString()))
        }

        if (players.isEmpty()) throw Exception("Kein Player der ausgewählten Hoster vorhanden (siehe Einstellungen)")

        return players.parallelCatchingFlatMapBlocking { (hoster, language, url) ->
            when (hoster) {
                SConstants.NAME_VOE -> VoeExtractor(client, headers).videosFromUrl(url, "($language) ")
                SConstants.NAME_DOOD -> DoodExtractor(client).videosFromUrl(url, "Doodstream $language")
                else -> StreamTapeExtractor(client).videosFromUrl(url, "Streamtape $language")
            }
        }.ifEmpty { throw Exception("Kein Hoster hat ein Video geliefert, bitte später erneut versuchen") }
    }

    private data class Player(val hoster: String, val language: String, val url: String)

    /** The hoster a play link redirects to, the link's own address if the site holds it back, null if it was removed. */
    private fun resolvePlayUrl(playUrl: String, episodeUrl: String): HttpUrl? {
        val playHeaders = headers.newBuilder().set("Referer", episodeUrl).build()
        return client.newCall(GET(playUrl, playHeaders, CacheControl.FORCE_NETWORK)).execute().use {
            val finalUrl = it.request.url
            when {
                it.code == 404 || it.code == 410 -> null
                finalUrl.host != baseUrl.toHttpUrl().host -> finalUrl
                else -> META_REFRESH_REGEX.find(it.body.string())?.groupValues?.get(1)?.toHttpUrlOrNull() ?: finalUrl
            }
        }
    }

    /** Some players are only named "Provider", so their hoster is known once the link has been followed. */
    private fun hosterFromHost(host: String): String? = when {
        host.contains("voe") -> SConstants.NAME_VOE
        host.contains("dood") || host.contains("vidply") -> SConstants.NAME_DOOD
        host.contains("streamtape") -> SConstants.NAME_STAPE
        else -> null
    }

    private fun getlanguage(langkey: String): String? {
        when {
            langkey.contains("${SConstants.KEY_GER_SUB}") -> {
                return "Deutscher Sub"
            }

            langkey.contains("${SConstants.KEY_GER_DUB}") -> {
                return "Deutscher Dub"
            }

            langkey.contains("${SConstants.KEY_ENG_SUB}") -> {
                return "Englischer Sub"
            }

            else -> {
                return null
            }
        }
    }

    override fun videoFromElement(element: Element): Video = throw UnsupportedOperationException()

    override fun List<Video>.sort(): List<Video> {
        // The preference stores the hoster's address, but the videos come from other hosts: compare names.
        val hosterIndex = SConstants.HOSTER_URLS.indexOf(preferences.getString(SConstants.PREFERRED_HOSTER, null))
        val hoster = SConstants.HOSTER_NAMES.getOrNull(hosterIndex)
        val subPreference = preferences.getString(SConstants.PREFERRED_LANG, "Sub")!!

        return sortedWith(
            compareByDescending<Video> { it.quality.contains(subPreference) }
                .thenByDescending { hoster != null && it.quality.contains(hoster, true) },
        )
    }

    override fun videoUrlParse(document: Document): String = throw UnsupportedOperationException()

    // ===== PREFERENCES ======
    @Suppress("UNCHECKED_CAST")
    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val hosterPref = ListPreference(screen.context).apply {
            key = SConstants.PREFERRED_HOSTER
            title = "Standard-Hoster"
            entries = SConstants.HOSTER_NAMES
            entryValues = SConstants.HOSTER_URLS
            setDefaultValue(SConstants.URL_STAPE)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }
        val subPref = ListPreference(screen.context).apply {
            key = SConstants.PREFERRED_LANG
            title = "Bevorzugte Sprache"
            entries = SConstants.LANGS
            entryValues = SConstants.LANGS
            setDefaultValue(SConstants.LANG_GER_SUB)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }
        val hosterSelection = MultiSelectListPreference(screen.context).apply {
            key = SConstants.HOSTER_SELECTION
            title = "Hoster auswählen"
            entries = SConstants.HOSTER_NAMES
            entryValues = SConstants.HOSTER_NAMES
            setDefaultValue(SConstants.HOSTER_NAMES.toSet())

            setOnPreferenceChangeListener { _, newValue ->
                preferences.edit().putStringSet(key, newValue as Set<String>).commit()
            }
        }
        screen.addPreference(subPref)
        screen.addPreference(hosterPref)
        screen.addPreference(hosterSelection)
    }

    companion object {
        private val META_REFRESH_REGEX = Regex("""url='([^']+)'""", RegexOption.IGNORE_CASE)

        // "2026 – NA" or "2002 – 2007" below the title
        private val ONGOING_REGEX = Regex("""\d{4}\s*[-–]\s*NA\b""")
        private val COMPLETED_REGEX = Regex("""\d{4}\s*[-–]\s*\d{4}""")
    }
}
