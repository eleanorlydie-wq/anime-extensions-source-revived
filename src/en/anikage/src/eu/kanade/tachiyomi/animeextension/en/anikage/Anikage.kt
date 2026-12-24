package eu.kanade.tachiyomi.animeextension.en.anikage

import android.content.SharedPreferences
import androidx.preference.PreferenceScreen
import aniyomi.lib.playlistutils.PlaylistUtils
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimeUpdateStrategy
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.interceptor.rateLimitHost
import keiyoushi.utils.addListPreference
import keiyoushi.utils.addSwitchPreference
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMap
import keiyoushi.utils.parseAs
import keiyoushi.utils.tryParse
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

class Anikage :
    AnimeHttpSource(),
    ConfigurableAnimeSource {

    override val baseUrl: String = "https://anikage.cc"

    override val lang: String = "en"

    override val supportsLatest: Boolean = true
    override val supportsRelatedAnimes = false

    override val name: String = "Anikage"

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Origin", baseUrl)
        .set("Referer", "$baseUrl/")

    override val client = network.client.newBuilder()
        .rateLimitHost(baseUrl.toHttpUrl(), 5, 1.seconds)
        .build()

    private val preferences by getPreferencesLazy()

    override fun getFilterList(): AnimeFilterList = AnikageFilters.FILTER_LIST

    override fun popularAnimeRequest(page: Int): Request {
        val requestUrl = ANIKAGE_API_URL
            .newBuilder()
        requestUrl.addQueryParameter("page", page.toString())
        requestUrl.addQueryParameter("sort", "popularity")
        requestUrl.addQueryParameter("limit", RESULTS_PER_PAGE.toString())
        requestUrl.addQueryParameter("adult", preferences.isAdult.toString())

        return buildGet(requestUrl.build())
    }

    override fun popularAnimeParse(response: Response) = parseAnime(response)

    override fun searchAnimeRequest(
        page: Int,
        query: String,
        filters: AnimeFilterList,
    ): Request {
        val searchParams = AnikageFilters.getSearchParameters(filters)
        val requestUrl = ANIKAGE_API_URL
            .newBuilder()
        requestUrl.addQueryParameter("page", page.toString())
        requestUrl.addQueryParameter("limit", RESULTS_PER_PAGE.toString())
        if (query != "") requestUrl.addQueryParameter("q", query)
        if (searchParams.sortBy.isNotEmpty()) {
            requestUrl.addQueryParameter("sort", mapSort(searchParams.sortBy))
        }
        if (searchParams.status != "ALL") {
            requestUrl.addQueryParameter("status", searchParams.status)
        }
        if (searchParams.season != "ALL") {
            requestUrl.addQueryParameter("season", searchParams.season)
        }
        if (searchParams.origin != "ALL") {
            requestUrl.addQueryParameter("country", searchParams.origin)
        }
        if (searchParams.types != "ALL") {
            requestUrl.addQueryParameter("format", searchParams.types)
        }
        if (searchParams.releaseYear != "ALL") {
            requestUrl.addQueryParameter("yearMin", searchParams.releaseYear)
            requestUrl.addQueryParameter("yearMax", searchParams.releaseYear)
        }
        if (searchParams.genres.isNotEmpty()) {
            requestUrl.addQueryParameter("genres", searchParams.genres.joinToString(","))
        }
        requestUrl.addQueryParameter("adult", preferences.isAdult.toString())

        return buildGet(requestUrl.build())
    }

    override fun searchAnimeParse(response: Response): AnimesPage = parseAnime(response)

    override fun latestUpdatesRequest(page: Int): Request {
        val requestUrl = ANIKAGE_API_URL
            .newBuilder()
        requestUrl.addQueryParameter("page", page.toString())
        requestUrl.addQueryParameter("sort", "updated")
        requestUrl.addQueryParameter("limit", RESULTS_PER_PAGE.toString())
        requestUrl.addQueryParameter("adult", preferences.isAdult.toString())

        return buildGet(requestUrl.build())
    }

    override fun latestUpdatesParse(response: Response) = parseAnime(response)

    override fun getAnimeUrl(anime: SAnime): String = "$baseUrl${anime.url}"

    override fun animeDetailsRequest(anime: SAnime): Request {
        val animeId = anime.url.removeSuffix("/").substringAfterLast("/")
        return GET("$baseUrl/api/media/anime/$animeId", headers)
    }

    override fun animeDetailsParse(response: Response): SAnime {
        val details = response.parseAs<DetailsResponse>().anime

        return SAnime.create().apply {
            details.title.preferred()?.let { title = it }
            thumbnail_url = details.coverImage?.best()
            description = details.description?.let { Jsoup.parse(it.replace("\n", "")).wholeText().trim() }
            genre = details.genres.orEmpty().joinToString()
            author = details.studios.orEmpty()
                .let { studios -> studios.filter { it.isAnimationStudio }.ifEmpty { studios } }
                .joinToString { it.name }
            status = parseStatus(details.status)
            update_strategy = if (status == SAnime.COMPLETED) {
                AnimeUpdateStrategy.ONLY_FETCH_ONCE
            } else {
                AnimeUpdateStrategy.ALWAYS_UPDATE
            }
        }
    }

    override fun episodeListParse(response: Response) = throw UnsupportedOperationException()

    override fun episodeListRequest(anime: SAnime): Request {
        val animeId = anime.url.removeSuffix("/").substringAfterLast("/")
        val getHeaders = headersBuilder()
            .set("Referer", "$baseUrl${anime.url}")
            .add("Accept", "*/*")
            .add("Sec-Fetch-Site", "same-origin")
            .add("Sec-Fetch-Mode", "cors")
            .add("Sec-Fetch-Dest", "empty")
            .build()

        return GET(animeId.animeEpisodeBuilder(), headers = getHeaders)
    }

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
        val animeId = anime.url.removeSuffix("/").substringAfterLast("/")

        // The endpoint returns a bare array now; older deployments wrapped it in { episodes: [...] }
        val body = client.newCall(episodeListRequest(anime))
            .awaitSuccess()
            .use { it.body.string() }
        val episodesData = if (body.trimStart().startsWith("[")) {
            body.parseAs<List<EpisodeResult>>()
        } else {
            body.parseAs<EpisodeListResponse>().episodes
        }

        val episode = episodesData.reversed().map {
            SEpisode.create().apply {
                episode_number = it.number.toFloat()
                name = if (!it.title.isNullOrBlank()) {
                    "Episode ${it.number} - ${it.title}"
                } else {
                    "Episode ${it.number}"
                }
                date_upload = DATE_FORMAT.tryParse(it.airDate)
                setUrlWithoutDomain(
                    animeEpisodeUrlFormat(
                        animeId,
                        it.number,
                    ),
                )
            }
        }
        return episode
    }

    // Video Links

    private fun videoListRequestUrl(episode: SEpisode, type: String, provider: String): String = "$baseUrl${episode.url}?lang=${type.lowercase()}&provider=$provider"

    // The server names change often, so ask which ones this episode has.
    // Embed servers only offer an external player page, not a stream.
    private suspend fun getServers(episode: SEpisode): List<Server> = client.newCall(
        GET("$baseUrl${episode.url.removeSuffix("/sources")}/servers", headers),
    )
        .awaitSuccess()
        .parseAs<ServersResponse>()
        .servers
        .filterNot { it.embed }

    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val servers = getServers(episode)
        val sub = servers.filter { "sub" in it.subTypes }
            .sortedByDescending { it.providerId == preferences.subSource }
            .map { "Sub" to it.providerId }
        val dub = servers.filter { "dub" in it.subTypes }
            .sortedByDescending { it.providerId == preferences.dubSource }
            .map { "Dub" to it.providerId }
        val providers = if (preferences.subOrDub == "dub") dub + sub else sub + dub

        val playlistUtils = PlaylistUtils(client, headers)
        var rateLimited = false

        return providers.parallelCatchingFlatMap { (type, provider) ->
            // The site answers 15 of these requests per minute, the preferred servers come first
            val episodeData = client.newCall(
                GET(videoListRequestUrl(episode, type, provider), headers),
            )
                .await()
                .also { if (it.code == 429) rateLimited = true }
                .parseAs<EpisodeSource>()

            val tracks = episodeData.subtitles
                .filterNot { it.kind == "thumbnails" }
                .map { Track("$PROXY_URL/stream/${it.file}", it.label ?: "Unknown") }

            episodeData.sources.parallelCatchingFlatMap { source ->
                val videoUrl = source.episodeSourceUrl()
                if (source.isM3U8 == true) {
                    playlistUtils.extractFromHls(
                        playlistUrl = videoUrl,
                        masterHeaders = headers,
                        videoHeaders = headers,
                        videoNameGen = { "$type - $provider - ${source.quality} - $it" },
                        subtitleList = tracks,
                    )
                } else {
                    Video(
                        url = videoUrl,
                        quality = "$type - $provider - ${source.quality}",
                        videoUrl = videoUrl,
                        subtitleTracks = tracks,
                        headers = headers,
                    ).let(::listOf)
                }
            }
        }.ifEmpty {
            throw Exception(if (rateLimited) "Too many requests, try again in a minute" else "No playable server for this episode")
        }
    }

    // Utils

    private fun String.animeEpisodeBuilder(): String = "$baseUrl/api/media/anime/$this/episodes"
    private fun animeEpisodeUrlFormat(id: String, number: Int): String = "$baseUrl/api/media/anime/$id/episodes/$number/sources"

    // The filter list stores AniList-style sort keys; the browse endpoint
    // now expects its own short-form sort values instead.
    private fun mapSort(sort: String): String = when (sort) {
        "POPULARITY_DESC" -> "popularity"
        "SCORE_DESC" -> "score"
        "TRENDING_DESC" -> "trending"
        "FAVOURITES_DESC" -> "favourites"
        "START_DATE_DESC" -> "year"
        "ID_DESC" -> "updated"
        "TITLE_ENGLISH" -> "title"
        else -> "popularity"
    }

    private fun parseAnime(response: Response): AnimesPage {
        val jsonData = response.parseAs<AnikageResponse>()

        val animes = jsonData.data.map {
            SAnime.create().apply {
                setUrlWithoutDomain("/anime/info/${it.slug}")
                thumbnail_url = it.coverImage?.best()
                title = it.title.preferred() ?: it.slug
                description = null
                status = parseStatus(it.status)
                update_strategy = AnimeUpdateStrategy.ALWAYS_UPDATE
                genre = it.genres.orEmpty().joinToString()
            }
        }

        return AnimesPage(animes, jsonData.hasNext)
    }

    private fun Title.preferred(): String? = if (preferences.titleStyle == "english") {
        english ?: romaji ?: native
    } else {
        romaji ?: english ?: native
    }

    private fun parseStatus(status: String?): Int = when (status) {
        "FINISHED" -> SAnime.COMPLETED
        "RELEASING" -> SAnime.ONGOING
        "CANCELLED" -> SAnime.CANCELLED
        "HIATUS" -> SAnime.ON_HIATUS
        else -> SAnime.UNKNOWN
    }

    private fun buildGet(url: HttpUrl): Request {
        val postHeaders = headers.newBuilder().apply {
            set("Accept", "*/*")
            set("Host", ANIKAGE_API_URL.host)
            set("Origin", baseUrl)
            set("Referer", "$ANIKAGE_API/")
        }.build()

        return GET(url, headers = postHeaders)
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        screen.addListPreference(
            key = PREF_SITE_TITLE_FORMAT,
            title = "Preferred Title Style",
            entries = listOf("english", "romaji"),
            entryValues = listOf("english", "romaji"),
            default = PREF_SITE_TITLE_DEFAULT,
            summary = "%s",
        )

        screen.addSwitchPreference(
            key = PREF_ADULT_KEY,
            title = "Enable NSFW Content",
            summary = "Show adult content in search results and popular anime",
            default = PREF_ADULT_DEFAULT,
        )

        screen.addListPreference(
            key = PREF_ISSUBORDUB_SOURCE,
            title = "Sub or Dub?",
            entries = listOf("sub", "dub"),
            entryValues = listOf("sub", "dub"),
            default = PREF_ISSUBORDUB_DEFAULT,
            summary = "%s",
        )

        screen.addListPreference(
            key = PREF_SUB_SOURCE,
            title = "Preferred Sub Server",
            entries = PROVIDERS,
            entryValues = PROVIDERS,
            default = PREF_SUB_DEFAULT,
            summary = "%s",
        )

        screen.addListPreference(
            key = PREF_DUB_SOURCE,
            title = "Preferred Dub Server",
            entries = PROVIDERS,
            entryValues = PROVIDERS,
            default = PREF_DUB_DEFAULT,
            summary = "%s",
        )
    }

    private val SharedPreferences.titleStyle
        get() = getString(PREF_SITE_TITLE_FORMAT, PREF_SITE_TITLE_DEFAULT)!!

    private val SharedPreferences.isAdult
        get() = getBoolean(PREF_ADULT_KEY, PREF_ADULT_DEFAULT)

    private val SharedPreferences.subOrDub
        get() = getString(PREF_ISSUBORDUB_SOURCE, PREF_ISSUBORDUB_DEFAULT)!!

    private val SharedPreferences.subSource
        get() = getString(PREF_SUB_SOURCE, PREF_SUB_DEFAULT)!!

    private val SharedPreferences.dubSource
        get() = getString(PREF_DUB_SOURCE, PREF_DUB_DEFAULT)!!

    companion object {
        private val DATE_FORMAT by lazy { SimpleDateFormat("yyyy-MM-dd", Locale.US) }

        private const val ANIKAGE_API = "https://anikage.cc/api/media/anime/browse"
        private val ANIKAGE_API_URL by lazy { ANIKAGE_API.toHttpUrl() }
        private const val RESULTS_PER_PAGE = 25
        private const val PREF_ADULT_KEY = "nsfw"
        private const val PREF_ADULT_DEFAULT = false

        // Only used for the preference lists
        private val PROVIDERS = listOf(
            "koto",
            "rai",
            "kage",
            "kite",
            "ken",
        )

        private const val PREF_SUB_SOURCE = "preferred_sub_source"
        private const val PREF_SUB_DEFAULT = "koto"

        private const val PREF_DUB_SOURCE = "preferred_dub_source"
        private const val PREF_DUB_DEFAULT = "koto"

        private const val PREF_ISSUBORDUB_SOURCE = "is_sub_or_dub"
        private const val PREF_ISSUBORDUB_DEFAULT = "sub"
        private const val PREF_SITE_TITLE_FORMAT = "title_format"
        private const val PREF_SITE_TITLE_DEFAULT = "english"
    }
}
