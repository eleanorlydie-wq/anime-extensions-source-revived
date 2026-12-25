package eu.kanade.tachiyomi.animeextension.es.mundodonghua

import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.filemoonextractor.FilemoonExtractor
import aniyomi.lib.playlistutils.PlaylistUtils
import aniyomi.lib.streamwishextractor.StreamWishExtractor
import aniyomi.lib.vidhideextractor.VidHideExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.lib.autoUnpacker
import keiyoushi.utils.bodyString
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.parseAs
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class MundoDonghua :
    ParsedAnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "MundoDonghua"

    override val baseUrl = "https://www.mundodonghua.com"

    override val lang = "es"

    override val supportsLatest = true

    private val preferences by getPreferencesLazy()

    // The player API answers with an empty body without it
    override fun headersBuilder() = super.headersBuilder().set("Referer", "$baseUrl/")

    override fun popularAnimeSelector() = "div.md-card-grid > div.md-card > a"

    override fun popularAnimeRequest(page: Int) = GET("$baseUrl/lista-donghuas/$page")

    override fun popularAnimeFromElement(element: Element) = SAnime.create().apply {
        setUrlWithoutDomain(element.attr("href"))
        title = element.selectFirst(".md-card-title")!!.text().removeSurrounding("\"")
        thumbnail_url = element.selectFirst("img")?.attr("abs:src")
    }

    override fun popularAnimeNextPageSelector() = "nav.md-pagination a:has(i.fa-chevron-right)"

    override fun latestUpdatesNextPageSelector() = popularAnimeNextPageSelector()

    override fun latestUpdatesFromElement(element: Element) = popularAnimeFromElement(element).apply {
        url = url.replace("/ver/", "/donghua/").substringBeforeLast("/")
        title = title.substringBeforeLast(" Episodio ")
    }

    // Several new episodes of a series are listed one by one
    override fun latestUpdatesParse(response: Response): AnimesPage {
        val page = super.latestUpdatesParse(response)
        return AnimesPage(page.animes.distinctBy { it.url }, page.hasNextPage)
    }

    override fun latestUpdatesRequest(page: Int) = GET("$baseUrl/lista-episodios/$page")

    override fun latestUpdatesSelector() = popularAnimeSelector()

    override fun animeDetailsParse(document: Document): SAnime {
        val anime = SAnime.create()
        anime.thumbnail_url = document.selectFirst("div.md-detail-poster img")?.attr("abs:src")
        anime.title = document.selectFirst("h1.md-detail-title")!!.text()
        anime.description = document.selectFirst("p.md-detail-synopsis")?.text()?.removeSurrounding("\"")
        anime.genre = document.select("div.md-genres-block a.md-genre-tag").joinToString { it.text() }
        anime.status = parseStatus(document.selectFirst("span.md-emision-badge")?.text().orEmpty())
        return anime
    }

    override fun episodeListSelector() = "div.md-ep-scroll ul.md-episode-list a"

    override fun episodeFromElement(element: Element): SEpisode {
        val episode = SEpisode.create()
        val epNum = element.attr("href").split("/").last()
        episode.setUrlWithoutDomain(element.attr("href"))
        episode.episode_number = epNum.toFloatOrNull() ?: 0f
        episode.name = "Episodio $epNum"
        return episode
    }

    // The site shows one tab per player, each written by its own packed script
    override fun videoListParse(response: Response): List<Video> {
        val scripts = response.asJsoup().select("script")
            .flatMap { PACKED_REGEX.findAll(it.data()).toList() }
            .mapNotNull { autoUnpacker(it.value) }
            .joinToString("\n")

        val players = PLAYER_REGEX.findAll(scripts).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val dmpro = DMPRO_REGEX.find(scripts)?.let { "dmpro" to it.groupValues[1] }

        return (listOfNotNull(dmpro) + players).distinct().parallelCatchingFlatMapBlocking { (tab, url) ->
            when (tab) {
                "dmpro" -> dmproVideos(url)

                "amagi" -> VoeExtractor(client, headers).videosFromUrl(url)

                "fmoon" -> {
                    // Byse only plays on the pages it allows and refuses other players
                    if ("byse" in url) return@parallelCatchingFlatMapBlocking emptyList()

                    val newHeaders = headers.newBuilder()
                        .set("Origin", "https://${url.toHttpUrl().host}")
                        .build()
                    FilemoonExtractor(client).videosFromUrl(url, prefix = "Filemoon:", headers = newHeaders)
                }

                "vhide" -> VidHideExtractor(client, headers).videosFromUrl(url) { "VidHide:$it" }

                "swish" -> StreamWishExtractor(client, headers).videosFromUrl(url) { "StreamWish:$it" }

                else -> emptyList()
            }
        }.ifEmpty { throw Exception("Ningún servidor compatible respondió para este episodio") }
    }

    /** The site's own player. */
    private fun dmproVideos(slug: String): List<Video> {
        val apiUrl = "$baseUrl/api_donghua.php".toHttpUrl().newBuilder().addQueryParameter("slug", slug).build()
        val player = client.newCall(GET(apiUrl, headers, CacheControl.FORCE_NETWORK)).execute()
            .parseAs<List<PlayerDto>>().lastOrNull() ?: return emptyList()

        val page = client.newCall(GET("$baseUrl/dmplayer/${player.url}", headers, CacheControl.FORCE_NETWORK)).execute()
            .bodyString()
        val manifest = MANIFEST_REGEX.find(page)?.groupValues?.get(1)?.replace("\\/", "/") ?: return emptyList()

        return PlaylistUtils(client, headers).extractFromHls(
            playlistUrl = baseUrl.toHttpUrl().resolve(manifest)!!.toString(),
            referer = "$baseUrl/",
            videoNameGen = { "Dmpro:$it" },
        )
    }

    override fun videoListSelector() = throw UnsupportedOperationException()

    override fun videoUrlParse(document: Document) = throw UnsupportedOperationException()

    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()

    override fun List<Video>.sort(): List<Video> {
        val preferred = preferences.getString("preferred_quality", PREF_QUALITY_DEFAULT)!!
        val server = preferred.substringBefore(":").replace("VoeCDN", "Voe")
        val quality = preferred.substringAfter(":", "")
        return sortedWith(
            compareByDescending<Video> { it.quality.startsWith("$server:") }
                .thenByDescending { it.quality.contains(quality) },
        )
    }

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val filterList = if (filters.isEmpty()) getFilterList() else filters
        val genreFilter = filterList.find { it is GenreFilter } as GenreFilter
        val listFilter = filterList.find { it is ListFilter } as ListFilter
        // A slash would end the search term
        val text = query.replace('/', ' ').trim()

        return when {
            text.isNotEmpty() -> GET(siteUrl("busquedas", text), headers)
            genreFilter.state != 0 -> GET(siteUrl("genero", genreFilter.toUriPart()), headers)
            else -> GET(siteUrl(listFilter.toUriPart(), page.toString()), headers)
        }
    }

    private fun siteUrl(vararg segments: String) = baseUrl.toHttpUrl().newBuilder()
        .apply { segments.forEach { addPathSegment(it) } }
        .build()

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        AnimeFilter.Header("La busqueda por texto ignora los filtros"),
        ListFilter(),
        AnimeFilter.Header("El género ignora la lista"),
        GenreFilter(),
    )

    private class ListFilter :
        UriPartFilter(
            "Lista",
            arrayOf(
                Pair("Todas", "lista-donghuas"),
                Pair("En emisión", "lista-donghuas-emision"),
                Pair("Finalizadas", "lista-donghuas-finalizados"),
                Pair("Recopiladas", "lista-donghuas-recopilados"),
            ),
        )

    private class GenreFilter :
        UriPartFilter(
            "Géneros",
            arrayOf(
                Pair("<Selecionar>", ""),
                Pair("Acción", "Acción"),
                Pair("Artes Marciales", "Artes Marciales"),
                Pair("Aventura", "Aventura"),
                Pair("Ciencia Ficción", "Ciencia Ficción"),
                Pair("Comedia", "Comedia"),
                Pair("Comida", "Comida"),
                Pair("Cultivación", "Cultivación"),
                Pair("Demonios", "Demonios"),
                Pair("Deportes", "Deportes"),
                Pair("Drama", "Drama"),
                Pair("Ecchi", "Ecchi"),
                Pair("Escolar", "Escolar"),
                Pair("Fantasía", "Fantasía"),
                Pair("Harem", "Harem"),
                Pair("Harem Inverso", "Harem Inverso"),
                Pair("Historico", "Historico"),
                Pair("Idols", "Idols"),
                Pair("Juegos", "Juegos"),
                Pair("Lucha", "Lucha"),
                Pair("Magia", "Magia"),
                Pair("Mechas", "Mechas"),
                Pair("Militar", "Militar"),
                Pair("Misterio", "Misterio"),
                Pair("Mitología", "Mitología"),
                Pair("Música", "Música"),
                Pair("Parodia", "Parodia"),
                Pair("Película", "Película"),
                Pair("Por Definir", "Por Definir"),
                Pair("Psicológico", "Psicológico"),
                Pair("Reencarnación", "Reencarnación"),
                Pair("Romance", "Romance"),
                Pair("Seinen", "Seinen"),
                Pair("Shojo", "Shojo"),
                Pair("Shonen", "Shonen"),
                Pair("Sobrenatural", "Sobrenatural"),
                Pair("Sucesos de la Vida", "Sucesos de la Vida"),
                Pair("Superpoderes", "Superpoderes"),
                Pair("Suspenso", "Suspenso"),
                Pair("Terror", "Terror"),
                Pair("Vampiros", "Vampiros"),
                Pair("Venganza", "Venganza"),
                Pair("Viaje a Otro Mundo", "Viaje a Otro Mundo"),
                Pair("Videojuegos", "Videojuegos"),
                Pair("Yaoi", "Yaoi"),
                Pair("Zombis", "Zombis"),
            ),
        )

    private open class UriPartFilter(displayName: String, val vals: Array<Pair<String, String>>) : AnimeFilter.Select<String>(displayName, vals.map { it.first }.toTypedArray()) {
        fun toUriPart() = vals[state].second
    }

    override fun searchAnimeFromElement(element: Element): SAnime = popularAnimeFromElement(element)

    override fun searchAnimeNextPageSelector(): String = popularAnimeNextPageSelector()

    override fun searchAnimeSelector(): String = popularAnimeSelector()

    private fun parseStatus(statusString: String): Int = when {
        statusString.contains("En Emisión") -> SAnime.ONGOING
        statusString.contains("Finalizada") -> SAnime.COMPLETED
        else -> SAnime.UNKNOWN
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val qualities = arrayOf("Dmpro", "Voe", "VidHide", "StreamWish", "Filemoon")
            .flatMap { server -> listOf("1080p", "720p", "480p").map { "$server:$it" } }
            .toTypedArray()
        val videoQualityPref = ListPreference(screen.context).apply {
            key = "preferred_quality"
            title = "Preferred quality"
            entries = qualities
            entryValues = qualities
            setDefaultValue(PREF_QUALITY_DEFAULT)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }
        screen.addPreference(videoQualityPref)
    }

    companion object {
        private const val PREF_QUALITY_DEFAULT = "Dmpro:1080p"

        private val PACKED_REGEX = Regex("eval\\(function\\(p,a,c,k,e,.*\\)\\)")

        // $("#vhide_play").append("<iframe src='https://...' ...
        private val PLAYER_REGEX = Regex("""#(\w+)_play"\)\.append\("<iframe src=\\?'([^'\\]+)""")
        private val DMPRO_REGEX = Regex(""""slug":"([^"]+)"""")
        private val MANIFEST_REGEX = Regex("""manifest:\s*"([^"]+)"""")
    }
}
