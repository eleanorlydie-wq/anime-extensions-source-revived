package eu.kanade.tachiyomi.animeextension.es.ennovelas

import android.util.Base64
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.playlistutils.PlaylistUtils
import aniyomi.lib.uqloadextractor.UqloadExtractor
import aniyomi.lib.vkextractor.VkExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.lib.autoUnpacker
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.parallelFlatMapBlocking
import keiyoushi.utils.parseAs
import keiyoushi.utils.useAsJsoup
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class EnNovelas :
    ParsedAnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "EnNovelas"

    override val baseUrl = "https://l.ennovelas-tv.com"

    override val lang = "es"

    override val supportsLatest = false

    private val preferences by getPreferencesLazy()

    override fun popularAnimeSelector(): String = ".block-post:has(> a[href*=/series/])"

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/series/${pagePath(page)}", headers)

    private fun pagePath(page: Int) = if (page > 1) "page/$page/" else ""

    override fun popularAnimeFromElement(element: Element): SAnime {
        val anime = SAnime.create()
        anime.setUrlWithoutDomain(element.select("a").attr("href"))
        anime.title = element.select("a .title").text()
        // The lists give "background-image:url(...)", the search gives the plain address.
        anime.thumbnail_url = element.select("[data-img]").attr("data-img").substringAfter("url(").substringBefore(")")
        return anime
    }

    override fun popularAnimeNextPageSelector(): String = ".pagination .current ~ a"

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()
        // The site doesn't always list the seasons in their order
        val seasons = document.select(".listSeasons li[data-season]").sortedBy { it.seasonNumber().toIntOrNull() }
        if (seasons.isEmpty()) return document.select(episodeListSelector()).map(::episodeFromElement).reversed()

        val ajaxHeaders = headers.newBuilder()
            .set("Referer", response.request.url.toString())
            .set("X-Requested-With", "XMLHttpRequest")
            .build()
        return seasons.parallelFlatMapBlocking { season ->
            val elements = if (season.hasClass("active")) {
                document.select(episodeListSelector())
            } else {
                val url = "$baseUrl/wp-content/themes/vo2023/temp/ajax/seasons.php?seriesID=${season.attr("data-season")}"
                client.newCall(GET(url, ajaxHeaders)).awaitSuccess().useAsJsoup().select(episodeListSelector())
            }
            elements.map { element ->
                episodeFromElement(element).apply { name = "T${season.seasonNumber()} - $name" }
            }
        }.onEachIndexed { index, episode -> episode.episode_number = index + 1F }.reversed()
    }

    private fun Element.seasonNumber() = text().filter(Char::isDigit)

    override fun episodeListSelector() = "a.epNum[href]"

    override fun episodeFromElement(element: Element) = SEpisode.create().apply {
        val number = element.selectFirst("span")?.text().orEmpty()
        setUrlWithoutDomain(element.attr("href"))
        name = "Capítulo $number"
        episode_number = number.toFloatOrNull() ?: 0F
    }

    override fun videoListParse(response: Response): List<Video> {
        val watchUrl = response.asJsoup().selectFirst("#btnServers a#btnWatch")?.attr("href").orEmpty()
        if (watchUrl.isEmpty()) throw Exception("The site has no player for this episode")

        return (decodeServers(watchUrl) ?: fetchServers(watchUrl))
            .map { it.trim().replace("/embed-embed-", "/embed-") }
            .distinct()
            .parallelCatchingFlatMapBlocking { link ->
                when {
                    link.contains("uqload") -> UqloadExtractor(client).videosFromUrl(link)
                    link.contains("vk.com") -> VkExtractor(client, headers).videosFromUrl(link, "VK - ")
                    link.contains("vidspeed") -> vidspeedVideos(link)
                    else -> emptyList()
                }
            }.ifEmpty { throw Exception("No player of this episode works at the moment") }
    }

    // The watch link carries the server list as base64 JSON, the same list its page shows.
    private fun decodeServers(watchUrl: String): List<String>? = runCatching {
        val post = watchUrl.toHttpUrl().queryParameter("post")!!
        String(Base64.decode(post, Base64.DEFAULT)).parseAs<Map<String, String>>().values.toList()
    }.getOrNull()

    private fun fetchServers(watchUrl: String): List<String> {
        val watchHeaders = headers.newBuilder().set("Referer", "$baseUrl/").build()
        return client.newCall(GET(watchUrl, watchHeaders)).execute().useAsJsoup()
            .select(".serversList li[data-server]")
            .mapNotNull { Jsoup.parse(it.attr("data-server")).selectFirst("iframe")?.attr("src") }
    }

    private fun vidspeedVideos(url: String): List<Video> {
        val script = client.newCall(GET(url, headers)).execute().useAsJsoup()
            .select("script")
            .firstOrNull { it.data().contains("eval(function(p,a,c,k,e,d)") }
            ?.let { autoUnpacker(it.data()) }
            ?: return emptyList()
        val playlistUrl = PLAYLIST_REGEX.find(script)?.groupValues?.get(1) ?: return emptyList()
        return PlaylistUtils(client, headers).extractFromHls(playlistUrl, referer = url, videoNameGen = { "Vidspeed - $it" })
    }

    override fun videoListSelector() = throw UnsupportedOperationException()

    override fun videoUrlParse(document: Document) = throw UnsupportedOperationException()

    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()

    override fun List<Video>.sort(): List<Video> {
        val server = preferences.getString(PREF_SERVER_KEY, PREF_SERVER_DEFAULT)!!
        return sortedByDescending { it.quality.contains(server, true) }
    }

    // =============================== Search ===============================
    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage = if (query.startsWith(PREFIX_SEARCH)) {
        val id = query.removePrefix(PREFIX_SEARCH)
        client.newCall(GET("$baseUrl/series/$id/", headers))
            .awaitSuccess()
            .use(::searchAnimeByIdParse)
    } else {
        super.getSearchAnime(page, query, filters)
    }

    private fun searchAnimeByIdParse(response: Response): AnimesPage {
        val details = animeDetailsParse(response.asJsoup())
            .apply {
                setUrlWithoutDomain(response.request.url.toString())
                initialized = true
            }
        return AnimesPage(listOf(details), false)
    }

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val selected = filters.filterIsInstance<QueryFilter>().filter { it.state != 0 }
        if (query.isBlank() && selected.isEmpty()) return popularAnimeRequest(page)

        val url = baseUrl.toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) addPathSegment("search").addPathSegment(query.trim())
            addPathSegments(pagePath(page))
            if (query.isBlank()) addQueryParameter("s", "")
            // Without this the site lists single episodes.
            addQueryParameter("post_type", "series")
            selected.forEach { addQueryParameter(it.parameter, it.selectedValue()) }
        }.build()
        return GET(url, headers)
    }

    override fun searchAnimeFromElement(element: Element) = popularAnimeFromElement(element)

    override fun searchAnimeNextPageSelector(): String = popularAnimeNextPageSelector()

    override fun searchAnimeSelector(): String = popularAnimeSelector()

    override fun animeDetailsParse(document: Document): SAnime {
        val anime = SAnime.create()
        val info = document.selectFirst(".singleSeries")!!
        anime.title = info.selectFirst("h1[itemprop=name]")!!.text()
        anime.thumbnail_url = info.selectFirst(".poster img")?.attr("abs:src")
        anime.description = info.selectFirst("h3.story")?.text()
        anime.genre = info.meta("Genero")
        anime.author = info.meta("Writer")
        anime.artist = info.meta("Actores")
        anime.status = parseStatus(info.meta("Status"))
        return anime
    }

    private fun Element.meta(label: String) = select(".getMeta:has(> label:contains($label)) > span").joinToString { it.text() }

    private fun parseStatus(statusString: String): Int = when {
        statusString.contains("Continuous") -> SAnime.ONGOING
        statusString.contains("Finished") -> SAnime.COMPLETED
        else -> SAnime.UNKNOWN
    }

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        GenreFilter(),
        YearFilter(),
        CountryFilter(),
    )

    private class GenreFilter :
        QueryFilter(
            "Género",
            "genre",
            arrayOf(
                Pair("Seleccionar", ""),
                Pair("Acción", "action"),
                Pair("Aventura", "adventure"),
                Pair("Bélico", "war"),
                Pair("Biografía", "biography"),
                Pair("Comedia", "comedy"),
                Pair("Crimen", "crime"),
                Pair("Drama", "drama"),
                Pair("Familia", "family"),
                Pair("Fantasía", "fantasy"),
                Pair("Historia", "history"),
                Pair("Misterio", "mystery"),
                Pair("Musical", "musical"),
                Pair("Reality", "reality-tv"),
                Pair("Romance", "romance"),
                Pair("Suspenso", "thriller"),
                Pair("Terror", "horror"),
            ),
        )

    private class YearFilter :
        QueryFilter(
            "Año",
            "years",
            arrayOf(Pair("Seleccionar", "")) + (2023 downTo 1981).map { Pair("$it", "$it") },
        )

    private class CountryFilter :
        QueryFilter(
            "País",
            "country",
            arrayOf(
                Pair("Seleccionar", ""),
                Pair("Argentina", "argentina"),
                Pair("Brasil", "brazil"),
                Pair("Chile", "chile"),
                Pair("Colombia", "colombia"),
                Pair("España", "spain"),
                Pair("Estados Unidos", "united-states"),
                Pair("Filipinas", "philippines"),
                Pair("India", "india"),
                Pair("México", "mexico"),
                Pair("Perú", "peru"),
                Pair("Turquía", "turkey"),
                Pair("Venezuela", "venezuela"),
            ),
        )

    private open class QueryFilter(displayName: String, val parameter: String, val vals: Array<Pair<String, String>>) : AnimeFilter.Select<String>(displayName, vals.map { it.first }.toTypedArray()) {
        fun selectedValue() = vals[state].second
    }

    override fun latestUpdatesNextPageSelector() = popularAnimeNextPageSelector()

    override fun latestUpdatesFromElement(element: Element) = popularAnimeFromElement(element)

    override fun latestUpdatesRequest(page: Int) = popularAnimeRequest(page)

    override fun latestUpdatesSelector() = popularAnimeSelector()

    companion object {
        const val PREFIX_SEARCH = "id:"

        private val PLAYLIST_REGEX = Regex("""file\s*:\s*"([^"]+\.m3u8[^"]*)"""")

        private const val PREF_SERVER_KEY = "preferred_server"
        private const val PREF_SERVER_DEFAULT = "Uqload"
        private val PREF_SERVER_ENTRIES = arrayOf("Uqload", "VK", "Vidspeed")
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_SERVER_KEY
            title = "Preferred server"
            entries = PREF_SERVER_ENTRIES
            entryValues = PREF_SERVER_ENTRIES
            setDefaultValue(PREF_SERVER_DEFAULT)
            summary = "%s"
        }.also(screen::addPreference)
    }
}
