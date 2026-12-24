package eu.kanade.tachiyomi.animeextension.de.moflixstream

import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.streamtapeextractor.StreamTapeExtractor
import aniyomi.lib.uqloadextractor.UqloadExtractor
import aniyomi.lib.vidaraextractor.VidaraExtractor
import eu.kanade.tachiyomi.animeextension.de.moflixstream.dto.AnimeDetailsDto
import eu.kanade.tachiyomi.animeextension.de.moflixstream.dto.EpisodePageDto
import eu.kanade.tachiyomi.animeextension.de.moflixstream.dto.EpisodePaginationDto
import eu.kanade.tachiyomi.animeextension.de.moflixstream.dto.ItemInfo
import eu.kanade.tachiyomi.animeextension.de.moflixstream.dto.PopularPaginationDto
import eu.kanade.tachiyomi.animeextension.de.moflixstream.dto.SearchDto
import eu.kanade.tachiyomi.animeextension.de.moflixstream.dto.SeasonPaginationDto
import eu.kanade.tachiyomi.animeextension.de.moflixstream.dto.VideoResponseDto
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.parseAs
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response

class MoflixStream :
    AnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "Moflix-Stream"

    override val baseUrl = "https://moflix-stream.xyz"

    override val lang = "de"

    override val supportsLatest = false

    override fun headersBuilder() = super.headersBuilder().add("Referer", "$baseUrl/")

    private val preferences by getPreferencesLazy()

    private val apiUrl = "$baseUrl/api/v1"

    // ============================== Popular ===============================
    override fun popularAnimeRequest(page: Int) = GET(
        "$apiUrl/channel/345?returnContentOnly=true&restriction=&order=rating:desc&paginate=simple&perPage=50&query=&page=$page",
        headers = Headers.headersOf("referer", "$baseUrl/movies?order=rating%3Adesc"),
    )

    override fun popularAnimeParse(response: Response): AnimesPage {
        val pagination = response.parseAs<PopularPaginationDto>().pagination

        val animeList = pagination.data.parseItems()
        val hasNextPage = pagination.current_page < (pagination.next_page ?: 1)
        return AnimesPage(animeList, hasNextPage)
    }

    // =============================== Latest ===============================
    override fun latestUpdatesParse(response: Response) = throw UnsupportedOperationException()

    override fun latestUpdatesRequest(page: Int) = throw UnsupportedOperationException()

    // =============================== Search ===============================
    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val url = "$apiUrl/search".toHttpUrl().newBuilder()
            .addPathSegment(query)
            .addQueryParameter("query", query)
            .build()
        val referer = "$baseUrl/search".toHttpUrl().newBuilder().addPathSegment(query).build()
        return GET(url, Headers.headersOf("referer", referer.toString()))
    }

    override fun searchAnimeParse(response: Response): AnimesPage {
        val data = response.parseAs<SearchDto>()
        val animeList = data.results.parseItems()
        return AnimesPage(animeList, false)
    }

    // =========================== Anime Details ============================
    override fun animeDetailsParse(response: Response) = SAnime.create().apply {
        val data = response.parseAs<AnimeDetailsDto>().title

        setUrlWithoutDomain("$apiUrl/titles/${data.id}?$ANIME_URL_QUERIES")
        title = data.name
        thumbnail_url = data.thumbnail
        genre = data.genres.joinToString { it.name }
        description = data.description
    }

    // ============================== Episodes ==============================
    override fun episodeListParse(response: Response): List<SEpisode> {
        val data = response.parseAs<EpisodePageDto>()
        val id = data.title.id
        val seasonsUrl = "$apiUrl/titles/$id/seasons"

        return when (val seasons = data.seasons) {
            null -> {
                SEpisode.create().apply {
                    name = "Film"
                    episode_number = 1F
                    setUrlWithoutDomain(response.request.url.toString())
                }.let(::listOf)
            }

            else -> {
                val seasonsList = buildList {
                    addAll(seasons.data)

                    var nextPage = seasons.next_page
                    while (nextPage != null) {
                        val req = GET("$seasonsUrl?perPage=8&query=&page=$nextPage", headers)
                        val res = client.newCall(req).execute().parseAs<SeasonPaginationDto>()
                        addAll(res.pagination.data)
                        nextPage = res.pagination.next_page
                    }
                }

                seasonsList.sortedByDescending { it.number }.flatMap { season ->
                    val seasonNum = season.number
                    val episodesData = buildList {
                        var nextPage: Int? = 1
                        while (nextPage != null) {
                            val req = GET("$seasonsUrl/$seasonNum/episodes?perPage=100&page=$nextPage", headers)
                            val res = client.newCall(req).execute().parseAs<EpisodePaginationDto>()
                            addAll(res.pagination.data)
                            nextPage = res.pagination.next_page
                        }
                    }

                    episodesData.reversed().map { episode ->
                        SEpisode.create().apply {
                            val epNum = episode.episode_number
                            episode_number = epNum.toFloat()
                            name = "Staffel $seasonNum Folge $epNum" + episode.name?.let { " : $it" }.orEmpty()
                            setUrlWithoutDomain("$seasonsUrl/$seasonNum/episodes/$epNum?load=videos,compactCredits,primaryVideo")
                        }
                    }
                }
            }
        }
    }

    // ============================ Video Links =============================
    private val streamtapeExtractor by lazy { StreamTapeExtractor(client) }
    private val uqloadExtractor by lazy { UqloadExtractor(client) }
    private val vidaraExtractor by lazy { VidaraExtractor(client, headers) }

    override fun videoListParse(response: Response): List<Video> {
        val selection = preferences.getStringSet(PREF_SERVERS_KEY, PREF_SERVERS_DEFAULT)!!
        val data = response.parseAs<VideoResponseDto>().run { episode ?: title }

        return data?.videos.orEmpty().mapNotNull { it.src }.distinct().parallelCatchingFlatMapBlocking { url ->
            getVideosFromUrl(url, selection)
        }.ifEmpty { throw Exception("Kein unterstützter Hoster hat ein Video geliefert") }
    }

    // The API names every embed "Mirror <n>", so the server is told apart by its domain name.
    private suspend fun getVideosFromUrl(url: String, selection: Set<String>): List<Video> {
        val domain = url.toHttpUrlOrNull()?.host?.substringBeforeLast('.')?.substringAfterLast('.') ?: return emptyList()
        val server = PREF_SERVERS_VALUES.firstOrNull(domain::startsWith)?.takeIf(selection::contains)

        return when (server) {
            "streamtape" -> streamtapeExtractor.videosFromUrl(url)
            "uqload" -> uqloadExtractor.videosFromUrl(url)
            "vidara" -> vidaraExtractor.videosFromUrl(url)
            else -> emptyList()
        }
    }

    override fun List<Video>.sort(): List<Video> {
        val server = preferences.getString(PREF_SERVER_KEY, PREF_SERVER_DEFAULT)!!

        return sortedByDescending { it.quality.contains(server, true) }
    }

    // ============================== Settings ==============================
    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_SERVER_KEY
            title = PREF_SERVER_TITLE
            entries = PREF_SERVERS_ENTRIES
            entryValues = PREF_SERVERS_VALUES
            setDefaultValue(PREF_SERVER_DEFAULT)
            summary = "%s"
        }.also(screen::addPreference)

        MultiSelectListPreference(screen.context).apply {
            key = PREF_SERVERS_KEY
            title = PREF_SERVERS_TITLE
            entries = PREF_SERVERS_ENTRIES
            entryValues = PREF_SERVERS_VALUES
            setDefaultValue(PREF_SERVERS_DEFAULT)
        }.also(screen::addPreference)
    }

    // ============================= Utilities ==============================

    private fun List<ItemInfo>.parseItems() = map {
        SAnime.create().apply {
            title = it.name
            setUrlWithoutDomain("$apiUrl/titles/${it.id}?$ANIME_URL_QUERIES")
            thumbnail_url = it.thumbnail
        }
    }

    companion object {
        private const val ANIME_URL_QUERIES = "load=images,genres,productionCountries,keywords,videos,primaryVideo,seasons,compactCredits"

        private val PREF_SERVERS_ENTRIES = arrayOf("Streamtape", "Uqload", "Vidara")
        private val PREF_SERVERS_VALUES = arrayOf("streamtape", "uqload", "vidara")

        private const val PREF_SERVER_KEY = "preferred_server"
        private const val PREF_SERVER_TITLE = "Standard-Hoster"
        private const val PREF_SERVER_DEFAULT = "streamtape"

        private const val PREF_SERVERS_KEY = "enabled_servers"
        private const val PREF_SERVERS_TITLE = "Hoster auswählen"
        private val PREF_SERVERS_DEFAULT = PREF_SERVERS_VALUES.toSet()
    }
}
