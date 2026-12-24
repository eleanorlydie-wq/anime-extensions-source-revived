package eu.kanade.tachiyomi.animeextension.es.locopelis

import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.filemoonextractor.FilemoonExtractor
import aniyomi.lib.okruextractor.OkruExtractor
import aniyomi.lib.streamtapeextractor.StreamTapeExtractor
import aniyomi.lib.vidhideextractor.VidHideExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.parseAs
import keiyoushi.utils.tryParse
import keiyoushi.utils.useAsJsoup
import kotlinx.serialization.Serializable
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.text.SimpleDateFormat
import java.util.Locale

class LocoPelis :
    ParsedAnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "LocoPelis"

    override val baseUrl = "https://www.locopelis.com"

    override val lang = "es"

    override val supportsLatest = true

    private val preferences by getPreferencesLazy()

    companion object {
        private const val PREF_QUALITY_KEY = "preferred_quality"
        private const val PREF_QUALITY_DEFAULT = "1080"
        private val QUALITY_LIST = arrayOf("1080", "720", "480", "360")

        private const val PREF_SERVER_KEY = "preferred_server"
        private const val PREF_SERVER_DEFAULT = "DoodStream"
        private val SERVER_LIST = arrayOf("Okru", "DoodStream", "StreamTape", "StreamHideVid", "Filemoon")

        private const val PLAYER_PATH = "/player/index.php?h="

        private val DATE_FORMATTER by lazy {
            SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        }

        private val SCRIPT_PARAM_REGEX = Regex("""(\w+): "([^"]*)"""")
    }

    override fun popularAnimeSelector(): String = "ul.peliculas li.peli_bx"

    override fun popularAnimeRequest(page: Int): Request = GET(listingUrl("pelicula/peliculas-mas-vistas", page))

    // "?page=1" only redirects to the plain address, and later pages have their own path
    private fun listingUrl(path: String, page: Int) = if (page > 1) "$baseUrl/$path/page/$page/" else "$baseUrl/$path"

    override fun popularAnimeFromElement(element: Element): SAnime = SAnime.create().apply {
        title = element.select(".titpeli").text()
        thumbnail_url = element.select("div.peli_img div.peli_img_img a img").attr("abs:src")
        setUrlWithoutDomain(element.select("div.peli_img div.peli_img_img a").attr("href"))
    }

    override fun popularAnimeNextPageSelector(): String = ".pagination-locopelis .page-item.active + .page-item:not(.nav-endpoint)"

    private fun Document.playerFrames() = select(".tab_container .tab_content iframe").filter { it.playerSrc().isNotBlank() }

    private fun Element.playerSrc() = attr("data-src").ifBlank { attr("src") }.takeUnless { it.startsWith("about:") }.orEmpty()

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()
        return document.playerFrames().take(1).map {
            SEpisode.create().apply {
                setUrlWithoutDomain(response.request.url.toString())
                name = "PELÍCULA"
                episode_number = 1f
                date_upload = DATE_FORMATTER.tryParse(document.selectFirst("meta[property=og:updated_time]")?.attr("content"))
            }
        }
    }

    override fun episodeListSelector() = "uwu"

    override fun episodeFromElement(element: Element) = throw UnsupportedOperationException()

    @Serializable
    private class PlayerDto(
        val url: String? = null,
        val status: Int = 0,
        val options: List<OptionDto>? = null,
    )

    @Serializable
    private class OptionDto(val name: String = "", val url: String = "")

    private fun Document.scriptParams(marker: String): Map<String, String> = SCRIPT_PARAM_REGEX
        .findAll(selectFirst("script:containsData($marker)")?.data().orEmpty())
        .associate { it.groupValues[1] to it.groupValues[2] }

    // The embedded players are click-to-play stubs: the play button opens the loader page, and
    // the loader page posts the values it carries to player/api.php, which names the real host
    private fun resolvePlayer(url: String): List<String> {
        if (PLAYER_PATH !in url) return listOf(url)
        val click = client.newCall(GET(url, headers)).execute().useAsJsoup().scriptParams("ks:")
        val loaderUrl = url.toHttpUrl().newBuilder().query(null)
            .addQueryParameter("h", click["h"])
            .addQueryParameter("ver", "si")
            .addQueryParameter("kt", click["kt"])
            .addQueryParameter("ks", click["ks"])
            .build()
        val payload = client.newCall(GET(loaderUrl, headers)).execute().useAsJsoup().scriptParams("_lpPayload")
        val body = FormBody.Builder().apply {
            listOf("h", "t", "s").forEach { add(it, payload[it].orEmpty()) }
        }.build()
        val refHeaders = headersBuilder().set("Referer", "$baseUrl/").set("X-Requested-With", "XMLHttpRequest").build()
        repeat(3) {
            val dto = client.newCall(POST("$baseUrl/player/api.php", refHeaders, body)).execute().use { it.parseAs<PlayerDto>() }
            if (dto.status == 2) {
                Thread.sleep(1500)
                return@repeat
            }
            val urls = (listOfNotNull(dto.url) + dto.options.orEmpty().map { it.url }).filter { it.startsWith("http") }
            return urls.distinct()
        }
        return emptyList()
    }

    override fun videoListParse(response: Response): List<Video> {
        val links = response.asJsoup().playerFrames()
            .parallelCatchingFlatMapBlocking { resolvePlayer(it.playerSrc()) }
            .distinct()
        if (links.isEmpty()) throw Exception("El sitio no entregó ningún servidor para esta película")

        return links.parallelCatchingFlatMapBlocking { link ->
            with(link) {
                when {
                    contains("streamtape") || contains("stp") || contains("stape")
                    -> StreamTapeExtractor(client).videosFromUrl(this, quality = "StreamTape")

                    contains("doodstream") || contains("dood.") || contains("d000d") || contains("ds2play") || contains("doods.") || contains("playmogo") || contains("myvidplay") || contains("my3cloud")
                    -> DoodExtractor(client).videosFromUrl(this, "DoodStream")

                    contains("ok.ru") || contains("okru") -> OkruExtractor(client).videosFromUrl(this)

                    contains("vidhide") || contains("streamhide") || contains("guccihide") || contains("streamvid")
                    -> VidHideExtractor(client, headers).videosFromUrl(this)

                    contains("filemoon") || contains("moonplayer")
                    -> FilemoonExtractor(client).videosFromUrl(this, "Filemoon - ")

                    // Byse is left out: it only plays on its own page and refuses other players
                    else -> emptyList()
                }
            }
        }.ifEmpty {
            val hosts = links.joinToString { it.substringAfter("//").substringBefore("/") }
            throw Exception("Ningún servidor compatible respondió: $hosts")
        }
    }

    override fun videoListSelector() = throw UnsupportedOperationException()

    override fun videoUrlParse(document: Document) = throw UnsupportedOperationException()

    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val filterList = if (filters.isEmpty()) getFilterList() else filters
        val genreFilter = filterList.find { it is GenreFilter } as GenreFilter
        return when {
            query.isNotBlank() -> GET(
                "$baseUrl/buscar/".toHttpUrl().newBuilder()
                    .addQueryParameter("q", query)
                    .addQueryParameter("page", page.toString())
                    .build(),
            )
            genreFilter.state != 0 && !genreFilter.toUriPart().contains("pelicula/") -> GET(listingUrl("categoria/${genreFilter.toUriPart()}", page))
            genreFilter.state != 0 && genreFilter.toUriPart().contains("pelicula/") -> GET(listingUrl(genreFilter.toUriPart(), page))
            else -> popularAnimeRequest(page)
        }
    }

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        AnimeFilter.Header("La busqueda por texto ignora el filtro"),
        GenreFilter(),
    )

    private class GenreFilter :
        UriPartFilter(
            "Géneros",
            arrayOf(
                Pair("<Selecionar>", ""),
                Pair("Últ. agregadas", "pelicula/ultimas-peliculas"),
                Pair("Más votadas", "pelicula/peliculas-mas-votadas"),
                Pair("Más visitadas", "pelicula/peliculas-mas-vistas"),
                Pair("Accion", "accion"),
                Pair("Animacion e Infantil", "animacion-e-infantil"),
                Pair("Anime", "anime"),
                Pair("Artes Marciales", "artes-marciales"),
                Pair("Aventura", "aventura"),
                Pair("Bélico (Guerra)", "belico"),
                Pair("Ciencia Ficcion", "ciencia-ficcion"),
                Pair("Comedia", "comedia"),
                Pair("Deporte", "deporte"),
                Pair("Documentales", "documentales"),
                Pair("Drama", "drama"),
                Pair("Eroticas +18", "eroticas"),
                Pair("Fantasia", "fantasia"),
                Pair("Intriga", "intriga"),
                Pair("Musical", "musical"),
                Pair("Religiosas", "religiosas"),
                Pair("Romance", "romance"),
                Pair("Suspenso", "suspenso"),
                Pair("Terror", "terror"),
                Pair("Western", "western"),
            ),
        )

    private open class UriPartFilter(displayName: String, val vals: Array<Pair<String, String>>) : AnimeFilter.Select<String>(displayName, vals.map { it.first }.toTypedArray()) {
        fun toUriPart() = vals[state].second
    }

    override fun searchAnimeFromElement(element: Element) = popularAnimeFromElement(element)

    override fun searchAnimeNextPageSelector(): String = popularAnimeNextPageSelector()

    override fun searchAnimeSelector(): String = popularAnimeSelector()

    override fun animeDetailsParse(document: Document): SAnime = SAnime.create().apply {
        document.selectFirst("h1.movie-title")?.let { title = it.text() }
        thumbnail_url = document.selectFirst("#primaryimage")?.attr("abs:src")
        description = document.selectFirst("#sinopsis")?.text()
        genre = document.select(".movie-pills .pill-genre, #tags .movie-tag-pill")
            .map { it.text().removePrefix("#") }
            .distinct()
            .joinToString()
        author = document.selectFirst(".director-name")?.text()
        artist = document.select(".actor-name").eachText().take(6).joinToString()
        status = SAnime.COMPLETED
    }

    override fun latestUpdatesNextPageSelector() = popularAnimeNextPageSelector()

    override fun latestUpdatesFromElement(element: Element) = popularAnimeFromElement(element)

    override fun latestUpdatesRequest(page: Int) = GET(listingUrl("pelicula/ultimas-peliculas", page))

    override fun latestUpdatesSelector() = popularAnimeSelector()

    override fun List<Video>.sort(): List<Video> {
        val quality = preferences.getString(PREF_QUALITY_KEY, PREF_QUALITY_DEFAULT)!!
        val server = preferences.getString(PREF_SERVER_KEY, PREF_SERVER_DEFAULT)!!
        return this.sortedWith(
            compareBy(
                { it.quality.contains(server, true) },
                { it.quality.contains(quality) },
                { Regex("""(\d+)p""").find(it.quality)?.groupValues?.get(1)?.toIntOrNull() ?: 0 },
            ),
        ).reversed()
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_SERVER_KEY
            title = "Preferred server"
            entries = SERVER_LIST
            entryValues = SERVER_LIST
            setDefaultValue(PREF_SERVER_DEFAULT)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }.also(screen::addPreference)

        ListPreference(screen.context).apply {
            key = PREF_QUALITY_KEY
            title = "Preferred quality"
            entries = QUALITY_LIST
            entryValues = QUALITY_LIST
            setDefaultValue(PREF_QUALITY_DEFAULT)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }.also(screen::addPreference)
    }
}
