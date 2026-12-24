package eu.kanade.tachiyomi.animeextension.de.aniworld

import androidx.preference.PreferenceScreen
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.filemoonextractor.FilemoonExtractor
import aniyomi.lib.streamtapeextractor.StreamTapeExtractor
import aniyomi.lib.vidmolyextractor.VidMolyExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import eu.kanade.tachiyomi.animeextension.de.aniworld.extractors.VidozaExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import keiyoushi.utils.addListPreference
import keiyoushi.utils.addSetPreference
import keiyoushi.utils.delegate
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.parseAs
import keiyoushi.utils.useAsJsoup
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class AniWorld :
    ParsedAnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "AniWorld"

    override val baseUrl = "https://aniworld.to"

    override val lang = "de"

    override val id: Long = 8286900189409315836

    override val supportsLatest = true

    private val preferences by getPreferencesLazy()
    override val client = network.client.newBuilder()
        .addInterceptor(DdosGuardInterceptor(network.client))
        .build()

    private val noRedirectClient by lazy {
        client.newBuilder().followRedirects(false).build()
    }

    // The site dropped "/stream" and lists films as season 0. Entries saved before that keep the
    // older form, so new ones are stored the same way. The site still redirects the older series
    // and episode addresses, only films need to be translated back, see videoListRequest.
    private fun String.toStoredUrl() = replaceFirst(SERIES_URL_REGEX, "/anime/stream/")
        .replace("/staffel-0/episode-", "/filme/film-")

    // ===== POPULAR ANIME =====
    override fun popularAnimeSelector(): String = "a.show-card:has(img[alt])"

    override fun popularAnimeNextPageSelector(): String? = null

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/beliebte-animes")

    // The same title can be in several sections of the page.
    override fun popularAnimeParse(response: Response): AnimesPage {
        val animes = super.popularAnimeParse(response).animes
        return AnimesPage(animes.distinctBy { it.url }, false)
    }

    override fun popularAnimeFromElement(element: Element): SAnime {
        val image = element.selectFirst("img")!!
        return SAnime.create().apply {
            title = image.attr("alt")
            // Some cards link to a season, the entry is always the series.
            url = element.attr("href").substringBefore("/staffel-").toStoredUrl()
            thumbnail_url = image.imageUrl()
        }
    }

    private fun Element.imageUrl() = attr("abs:data-src").ifEmpty { attr("abs:src") }

    // ===== LATEST ANIME =====
    override fun latestUpdatesSelector(): String = "section[aria-labelledby=v2-new-title] a.v2-poster"

    override fun latestUpdatesNextPageSelector(): String? = null

    override fun latestUpdatesRequest(page: Int): Request = GET(baseUrl)

    override fun latestUpdatesFromElement(element: Element) = SAnime.create().apply {
        title = element.selectFirst(".v2-poster__title")!!.text()
        url = element.attr("href").toStoredUrl()
        thumbnail_url = element.selectFirst("img")?.imageUrl()
    }

    // ===== SEARCH =====
    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val httpUrl = "$baseUrl/api/search/suggest".toHttpUrl().newBuilder().apply {
            addQueryParameter("term", query.trim())
        }.build()
        return GET(httpUrl)
    }
    override fun searchAnimeSelector() = throw UnsupportedOperationException()

    override fun searchAnimeNextPageSelector() = throw UnsupportedOperationException()

    override fun searchAnimeParse(response: Response): AnimesPage {
        val animes = response.parseAs<SearchDto>().shows.map {
            SAnime.create().apply {
                title = it.name
                url = it.url.toStoredUrl()
                thumbnail_url = it.poster?.let { poster -> "$baseUrl/media/images/channel/2x-thumb/$poster?format=webp" }
            }
        }
        return AnimesPage(animes, false)
    }

    @Serializable
    class SearchDto(
        val shows: List<ShowDto> = emptyList(),
    )

    @Serializable
    class ShowDto(
        val name: String,
        val url: String,
        val poster: String? = null,
    )

    override fun searchAnimeFromElement(element: Element) = throw UnsupportedOperationException()

    // ===== ANIME DETAILS =====
    override fun animeDetailsParse(document: Document): SAnime = SAnime.create().apply {
        title = document.selectFirst("h1.series-hero__title")!!.text()
        thumbnail_url = document.selectFirst(".series-hero__poster img")?.imageUrl()
        genre = document.select(".series-hero__genres a.series-genre-tag").joinToString { it.text() }
        description = document.selectFirst("[data-desc-body]")?.text()
        author = document.selectFirst("li.series-group:has(strong:contains(Produzent))")
            ?.select("a")?.joinToString { it.text() }
        status = SAnime.UNKNOWN
    }

    // ===== EPISODE =====
    override fun episodeListSelector() = throw UnsupportedOperationException()

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.useAsJsoup()
        val seasonsElements = document.select("#season-nav a[data-season-pill]")
        return seasonsElements.parallelCatchingFlatMapBlocking {
            parseEpisodesFromSeries(it)
        }.reversed()
    }

    private suspend fun parseEpisodesFromSeries(element: Element): List<SEpisode> {
        val seasonId = element.attr("abs:href")
        val episodesHtml = client.newCall(GET(seasonId)).awaitSuccess().useAsJsoup()
        val episodeElements = episodesHtml.select("table.episode-table tbody tr.episode-row")
        return episodeElements.mapNotNull { runCatching { episodeFromElement(it) }.getOrNull() }
    }

    override fun episodeFromElement(element: Element): SEpisode {
        val episode = SEpisode.create()
        val num = element.selectFirst("th.episode-number-cell")!!.text()
        val name = element.select(".episode-title-ger, .episode-title-eng")
            .map { it.text() }.firstOrNull { it.isNotEmpty() }?.let { " : $it" }.orEmpty()
        val url = EPISODE_URL_REGEX.find(element.attr("onclick"))!!.value.toStoredUrl()
        if (url.contains("/filme")) {
            episode.name = "Film $num$name"
        } else {
            val season = url
                .substringAfter("staffel-").substringBefore("/episode")
            episode.name = "Staffel $season Folge $num$name"
        }
        num.toFloatOrNull()?.let { episode.episode_number = it }
        episode.url = url
        return episode
    }

    // ===== VIDEO SOURCES =====
    private val voeExtractor by lazy { VoeExtractor(client, headers) }
    private val doodExtractor by lazy { DoodExtractor(client) }
    private val streamTapeExtractor by lazy { StreamTapeExtractor(client) }
    private val vidozaExtractor by lazy { VidozaExtractor(client) }
    private val filemoonExtractor by lazy { FilemoonExtractor(client) }
    private val vidmolyExtractor by lazy { VidMolyExtractor(client, headers) }

    override fun videoListRequest(episode: SEpisode): Request = GET(baseUrl + episode.url.replace("/filme/film-", "/staffel-0/episode-"), headers)

    override fun videoListSelector() = throw UnsupportedOperationException()

    override fun videoListParse(response: Response): List<Video> {
        val episodeUrl = response.request.url.toString()
        val document = response.useAsJsoup()
        val redirectlink = document.select("button.hb-host-item[data-play-url]")
        val allowedHosters = PREF_HOSTER_NAMES - excludedHosters
        return redirectlink.parallelCatchingFlatMapBlocking { elm ->
            val langkey = elm.attr("data-language-id")
            val language = getLanguage(langkey)
            val redirectgs = elm.attr("abs:data-play-url")
            val hoster = elm.attr("data-provider-name")
            val matchedHoster = allowedHosters
                .firstOrNull { hoster.contains(it, true) }
                ?: return@parallelCatchingFlatMapBlocking emptyList()
            val url = getRedirectedUrl(redirectgs, episodeUrl)
            when (matchedHoster) {
                NAME_VOE -> voeExtractor.videosFromUrl(url, "($language) ")
                NAME_DOOD -> doodExtractor.videoFromUrl(url, "($language)", false)?.let(::listOf)
                NAME_STAPE -> streamTapeExtractor.videoFromUrl(url, "($language) $NAME_STAPE")?.let(::listOf)
                NAME_VIZ -> vidozaExtractor.videoFromUrl(url, "($language) $NAME_VIZ")?.let(::listOf)
                NAME_FILEMOON -> filemoonExtractor.videosFromUrl(url, "($language) $NAME_FILEMOON ", headers)
                NAME_VIDMOLY -> vidmolyExtractor.videosFromUrl(url, "($language)")
                else -> null
            } ?: emptyList()
        }.ifEmpty { throw Exception("Kein unterstützter Hoster hat ein Video geliefert") }
    }

    private suspend fun getRedirectedUrl(url: String, referer: String): String {
        val redirectHeaders = headers.newBuilder().set("Referer", referer).build()
        return noRedirectClient.newCall(GET(url, redirectHeaders)).await().use {
            it.header("Location") ?: throw Exception("Keine Weiterleitung zum Hoster")
        }
    }

    private fun getLanguage(langKey: String) = LANGS.keys.firstOrNull { langKey.contains(it) }?.let { LANGS[it] } ?: "?"

    override fun videoFromElement(element: Element): Video = throw UnsupportedOperationException()

    override fun List<Video>.sort() = sortedWith(
        compareByDescending<Video> { it.quality.contains(preferredHoster, true) }
            .thenByDescending { it.quality.contains(preferredLang, true) },
    )

    override fun videoUrlParse(document: Document): String = throw UnsupportedOperationException()

    // ===== PREFERENCES ======
    private val preferredLang by preferences.delegate(PREF_LANG_KEY, PREF_LANG_DEFAULT)
    private val preferredHosterPref by preferences.delegate(PREF_HOSTER_KEY, PREF_HOSTER_DEFAULT)
    private val preferredHoster
        get() = preferredHosterPref.takeIf { it in PREF_HOSTER_NAMES } ?: PREF_HOSTER_DEFAULT
    private val excludedHosters by preferences.delegate(PREF_EXCLUDED_HOSTERS_KEY, emptySet<String>())

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        screen.addListPreference(
            key = PREF_LANG_KEY,
            title = "Bevorzugte Sprache",
            entries = PREF_LANGS,
            entryValues = PREF_LANGS,
            default = PREF_LANG_DEFAULT,
            summary = "%s",
        )
        screen.addListPreference(
            key = PREF_HOSTER_KEY,
            title = "Bevorzugter Hoster",
            entries = PREF_HOSTER_NAMES,
            entryValues = PREF_HOSTER_NAMES,
            default = PREF_HOSTER_DEFAULT,
            summary = "%s",
        )
        screen.addSetPreference(
            key = PREF_EXCLUDED_HOSTERS_KEY,
            title = "Ausgeschlossene Hoster",
            entries = PREF_HOSTER_NAMES,
            entryValues = PREF_HOSTER_NAMES,
            default = emptySet(),
            summary = "Wählen Sie die Hoster aus, die Sie nicht wünschen.",
        )
    }

    companion object {
        private val SERIES_URL_REGEX = Regex("""^/anime/(?:stream/)?""")
        private val EPISODE_URL_REGEX = Regex("""/anime/[^']+""")

        private const val PREF_HOSTER_KEY = "preferred_hoster"
        private const val PREF_EXCLUDED_HOSTERS_KEY = "excluded_hosters"
        private const val NAME_DOOD = "Doodstream"
        private const val NAME_STAPE = "Streamtape"
        private const val NAME_VOE = "VOE"
        private const val NAME_VIZ = "Vidoza"
        private const val NAME_FILEMOON = "Filemoon"
        private const val NAME_VIDMOLY = "Vidmoly"

        private val PREF_HOSTER_NAMES = listOf(NAME_VOE, NAME_DOOD, NAME_STAPE, NAME_VIZ, NAME_FILEMOON, NAME_VIDMOLY)
        private val PREF_HOSTER_DEFAULT = PREF_HOSTER_NAMES.first()

        private const val PREF_LANG_KEY = "preferred_lang"
        private val LANGS = mapOf(
            "3" to "Deutscher Sub",
            "1" to "Deutscher Dub",
            "2" to "Englischer Sub",
        )
        private val PREF_LANGS = LANGS.values.toList()
        private val PREF_LANG_DEFAULT = PREF_LANGS.first()
    }
}
