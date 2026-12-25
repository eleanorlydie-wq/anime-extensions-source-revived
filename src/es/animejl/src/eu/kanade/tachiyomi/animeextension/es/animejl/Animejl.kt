package eu.kanade.tachiyomi.animeextension.es.animejl

import android.util.Log
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.burstcloudextractor.BurstCloudExtractor
import aniyomi.lib.mp4uploadextractor.Mp4uploadExtractor
import aniyomi.lib.okruextractor.OkruExtractor
import aniyomi.lib.streamtapeextractor.StreamTapeExtractor
import aniyomi.lib.streamwishextractor.StreamWishExtractor
import aniyomi.lib.universalextractor.UniversalExtractor
import aniyomi.lib.uqloadextractor.UqloadExtractor
import aniyomi.lib.vidhideextractor.VidHideExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import aniyomi.lib.youruploadextractor.YourUploadExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.useAsJsoup
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.TimeUnit

class Animejl :
    ParsedAnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "Animejl"

    override val baseUrl = "https://www.anime-jl.net"

    override val lang = "es"

    override val supportsLatest = true

    private val preferences by getPreferencesLazy()

    companion object {
        private const val PREF_QUALITY_KEY = "preferred_quality"
        private const val PREF_QUALITY_DEFAULT = "720"
        private val QUALITY_LIST = arrayOf("1080", "720", "480", "360")

        private const val PREF_SERVER_KEY = "preferred_server"
        private const val PREF_SERVER_DEFAULT = "StreamWish"
        private val SERVER_LIST = arrayOf("StreamWish", "YourUpload", "Okru", "StreamTape", "StreamHideVid", "Voe", "Uqload", "Mp4upload", "VidHide", "BurstCloud")

        // Download pages, dead hosts and players that only work in the site's own page
        private val UNSUPPORTED_HOSTS = listOf("mega.nz", "hqq.", "animejl.top", "byse", "videovard.sx", "//sb")

        // StreamWish tries its mirrors one after the other, and they can all lead to the same dead host
        private const val MIRRORS_TIMEOUT = 10_000L
    }

    override fun popularAnimeSelector(): String = "div.Container ul.ListAnimes li article"

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/animes?order=rating&page=$page")

    override fun popularAnimeFromElement(element: Element): SAnime {
        val anime = SAnime.create()
        anime.setUrlWithoutDomain(element.select("div.Description a.Button").attr("abs:href"))
        anime.title = element.select("a h3").text()
        anime.thumbnail_url = element.select("a div.Image figure img").attr("src").replace("/storage", "$baseUrl/storage")
        anime.description = element.select("div.Description p:eq(2)").text().removeSurrounding("\"")
        return anime
    }

    override fun popularAnimeNextPageSelector(): String = "ul.pagination li a[rel=\"next\"]"

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()
        val episodeList = mutableListOf<SEpisode>()

        val script = document.select("script:containsData(var episodes =)").firstOrNull()?.data()
            ?: throw Exception("No se encontró la lista de episodios")

        val episodesPattern = Regex("var episodes = (\\[.*?]);", RegexOption.DOT_MATCHES_ALL)
        val episodesMatch = episodesPattern.find(script) ?: throw Exception("No se encontró la lista de episodios")
        val episodesString = episodesMatch.groupValues[1]

        val animeInfoPattern = Regex("var anime_info = \\[(.*?)];")
        val animeInfoMatch = animeInfoPattern.find(script) ?: throw Exception("No se encontró la lista de episodios")
        val animeInfo = animeInfoMatch.groupValues[1].split(",").map { it.trim('"') }

        val animeSlug = animeInfo.getOrNull(2) ?: ""
        val animeId = animeInfo.getOrNull(0) ?: ""
        val episodePattern = Regex("\\[(\\d+),\"(.*?)\",\"(.*?)\",\"(.*?)\"]")
        val episodeMatches = episodePattern.findAll(episodesString)

        episodeMatches.forEach { match ->
            try {
                val episodeNumber = match.groupValues[1].toIntOrNull() ?: 0
                val url = "$baseUrl/anime/$animeId/$animeSlug/episodio-$episodeNumber"
                val episode = SEpisode.create()
                episode.setUrlWithoutDomain(url)
                episode.episode_number = episodeNumber.toFloat()
                episode.name = "Episodio $episodeNumber"
                episodeList.add(episode)
            } catch (e: Exception) {
                Log.e("Animejl", "Error processing episode: ${e.message}")
            }
        }

        return episodeList.sortedByDescending { it.episode_number }
    }

    override fun episodeListSelector() = "uwu"

    override fun episodeFromElement(element: Element) = throw UnsupportedOperationException()

    /*--------------------------------Video extractors------------------------------------*/
    // The list is only shown once every server has answered, so a dead host must not hold it up.
    private val serverClient by lazy {
        client.newBuilder().connectTimeout(5, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
    }

    private val streamTapeExtractor by lazy { StreamTapeExtractor(serverClient) }
    private val okruExtractor by lazy { OkruExtractor(serverClient) }
    private val yourUploadExtractor by lazy { YourUploadExtractor(serverClient) }
    private val streamWishExtractor by lazy { StreamWishExtractor(serverClient, headers) }
    private val universalExtractor by lazy { UniversalExtractor(client) }
    private val vidHideExtractor by lazy { VidHideExtractor(serverClient, headers) }
    private val voeExtractor by lazy { VoeExtractor(serverClient, headers) }
    private val uqloadExtractor by lazy { UqloadExtractor(serverClient) }
    private val mp4uploadExtractor by lazy { Mp4uploadExtractor(serverClient) }
    private val burstCloudExtractor by lazy { BurstCloudExtractor(serverClient) }

    // The page of some films and specials is not "episodio-1" but e.g. "latino".
    // The saved address stays the same, the right page is looked up when it is opened.
    override suspend fun getVideoList(episode: SEpisode): List<Video> = try {
        super.getVideoList(episode)
    } catch (e: HttpException) {
        if (e.code != 404) throw e
        val animeUrl = episode.url.substringBeforeLast("/")
        val number = episode.url.substringAfterLast("episodio-")
        val document = client.newCall(GET(baseUrl + animeUrl, headers)).awaitSuccess().useAsJsoup()
        val episodes = document.selectFirst("script:containsData(var episodes =)")?.data()?.substringAfter("var episodes =")
        val page = episodes?.let { Regex("""\[$number,"([^"]+)"""").find(it) }?.groupValues?.get(1) ?: throw e
        super.getVideoList(SEpisode.create().apply { url = "$animeUrl/$page" })
    }

    override fun videoListParse(response: Response): List<Video> {
        val document = response.asJsoup()
        val scriptContent = document.selectFirst("script:containsData(var video = [)")?.data()
            ?: throw Exception("Este episodio no tiene servidores")
        val videoPattern = Regex("""video\[\d+] = '<iframe src="(.*?)"""")
        val matches = videoPattern.findAll(scriptContent)
        return matches.toList().parallelCatchingFlatMapBlocking { match ->
            val url = match.groupValues[1]
            when {
                UNSUPPORTED_HOSTS.any { it in url } -> emptyList()
                url.contains("streamtape") -> listOfNotNull(streamTapeExtractor.videoFromUrl(url))
                url.contains("ok.ru") -> okruExtractor.videosFromUrl(url)
                url.contains("yourupload") -> yourUploadExtractor.videoFromUrl(url, headers)
                url.contains("streamwish") || url.contains("playerwish") || url.contains("hgcloud") ->
                    withTimeoutOrNull(MIRRORS_TIMEOUT) { streamWishExtractor.videosFromUrl(url) }.orEmpty()
                url.contains("streamhidevid") || url.contains("vidhide") || url.contains("morencius") -> vidHideExtractor.videosFromUrl(url)
                url.contains("voe") -> voeExtractor.videosFromUrl(url)
                url.contains("uqload") -> uqloadExtractor.videosFromUrl(url)
                url.contains("mp4upload") -> mp4uploadExtractor.videosFromUrl(url, headers)
                url.contains("burstcloud") -> burstCloudExtractor.videoFromUrl(url, headers)
                else -> universalExtractor.videosFromUrl(url, headers)
            }
        }.ifEmpty { throw Exception("Ningún servidor compatible respondió para este episodio") }
    }

    override fun videoListSelector() = throw UnsupportedOperationException()

    override fun videoUrlParse(document: Document) = throw UnsupportedOperationException()

    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val params = AnimejlFilters.getSearchParameters(filters)
        return when {
            query.isNotBlank() -> GET("$baseUrl/animes?q=$query&page=$page")
            params.filter.isNotBlank() -> GET("$baseUrl/animes${params.getQuery()}&page=$page")
            else -> popularAnimeRequest(page)
        }
    }

    override fun getFilterList(): AnimeFilterList = AnimejlFilters.FILTER_LIST

    override fun searchAnimeFromElement(element: Element) = popularAnimeFromElement(element)

    override fun searchAnimeNextPageSelector(): String = popularAnimeNextPageSelector()

    override fun searchAnimeSelector(): String = popularAnimeSelector()

    override fun animeDetailsParse(document: Document): SAnime {
        val anime = SAnime.create()
        anime.thumbnail_url =
            document.selectFirst("div.AnimeCover div.Image figure img")!!.attr("abs:src")
        anime.title = document.selectFirst("div.Ficha.fchlt div.Container .Title")!!.text()
        anime.description = document.selectFirst("div.Description")!!.text().removeSurrounding("\"")
        anime.genre = document.select("nav.Nvgnrs a").joinToString { it.text() }
        anime.status = parseStatus(document.select("span.fa-tv").text())
        return anime
    }

    private fun parseStatus(statusString: String): Int = when {
        statusString.contains("En emision") -> SAnime.ONGOING
        statusString.contains("Finalizado") -> SAnime.COMPLETED
        else -> SAnime.UNKNOWN
    }

    override fun latestUpdatesNextPageSelector() = popularAnimeNextPageSelector()

    override fun latestUpdatesFromElement(element: Element) = popularAnimeFromElement(element)

    override fun latestUpdatesRequest(page: Int) = GET("$baseUrl/animes?order=updated&page=$page")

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
