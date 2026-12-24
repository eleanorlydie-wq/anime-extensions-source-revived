package eu.kanade.tachiyomi.animeextension.it.animeunity

import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import keiyoushi.utils.bodyString
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMap
import keiyoushi.utils.parallelMap
import keiyoushi.utils.parseAs
import keiyoushi.utils.useAsJsoup
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response

class AnimeUnity :
    AnimeHttpSource(),
    ConfigurableAnimeSource {
    override val name = "AnimeUnity"

    // TODO: Check frequency of url changes to potentially
    // add back overridable baseurl preference
    override val baseUrl = "https://animeunity.cv"

    override val lang = "it"

    override val supportsLatest = true

    private val preferences by getPreferencesLazy()

    private val apiHeaders: Headers by lazy {
        headersBuilder()
            .add("Accept", "application/json, text/plain, */*")
            .add("X-Requested-With", "XMLHttpRequest")
            .build()
    }

    // ============================== Popular ===============================

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/api/top-anime?popular=true&page=$page", apiHeaders)

    override fun popularAnimeParse(response: Response): AnimesPage = response.parseAs<AnimePageDto>().toAnimesPage()

    // =============================== Latest ===============================

    override fun latestUpdatesRequest(page: Int): Request = GET("$baseUrl/api/home/latest-episodes?page=$page", apiHeaders)

    override fun latestUpdatesParse(response: Response): AnimesPage = response.parseAs<LatestPageDto>().toAnimesPage()

    // =============================== Search ===============================

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val url = "$baseUrl/api/archive".toHttpUrl().newBuilder().apply {
            addQueryParameter("page", page.toString())
            if (query.isNotBlank()) addQueryParameter("query", query.trim())
            AnimeUnityFilters.applyTo(this, filters)
        }.build()

        return GET(url, apiHeaders)
    }

    override fun searchAnimeParse(response: Response): AnimesPage = popularAnimeParse(response)

    override fun getFilterList(): AnimeFilterList = AnimeUnityFilters.FILTER_LIST

    // =========================== Anime Details ============================

    override fun animeDetailsRequest(anime: SAnime): Request = GET("$baseUrl/anime/${anime.url}", headers)

    override fun animeDetailsParse(response: Response): SAnime = response.inertiaProps<AnimeProps>().anime.toSAnimeDetails()

    // ============================== Episodes ==============================

    override fun episodeListRequest(anime: SAnime): Request = animeDetailsRequest(anime)

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
        val props = client.newCall(episodeListRequest(anime)).awaitSuccess().inertiaProps<AnimeProps>()
        val loaded = props.loadedEpisodes

        // Entries of the old site can have been merged into another one, so the saved id is not used here
        val otherEpisodes = loaded.pageStarts.filter { it != loaded.start }.parallelMap { start ->
            client.newCall(GET("$baseUrl/api/anime/${props.anime.id}/episodes?start=$start", apiHeaders))
                .awaitSuccess()
                .parseAs<EpisodesDto>()
                .episodes
        }

        // The old site had a separate entry for the dub, keep the episode urls of both kinds
        val urlLanguage = if (anime.url.endsWith("-ita")) "ita" else "jpn"

        return (loaded.episodes + otherEpisodes.flatten()).mapNotNull { episode ->
            val videos = episode.videos
            val video = videos.firstOrNull { it.language == urlLanguage } ?: videos.firstOrNull() ?: return@mapNotNull null

            SEpisode.create().apply {
                name = "Episode ${episode.number}"
                episode_number = episode.number.substringBefore("-").toFloatOrNull() ?: 0F
                scanlator = videos.joinToString { it.language.uppercase() }
                url = "/anime/${anime.url}/${video.id}"
            }
        }.sortedByDescending { it.episode_number }
    }

    override fun episodeListParse(response: Response): List<SEpisode> = throw UnsupportedOperationException()

    // ============================ Video Links =============================

    override fun videoListRequest(episode: SEpisode): Request = GET(baseUrl + episode.url, headers)

    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val props = client.newCall(videoListRequest(episode)).awaitSuccess().inertiaProps<VideoProps>()

        val videoList = props.episode.videos.ifEmpty { listOf(props.video) }.parallelCatchingFlatMap { video ->
            val embedUrl = if (video.id == props.video.id) {
                props.embedUrl
            } else {
                val url = "$baseUrl${episode.url.substringBeforeLast("/")}/${video.id}"
                client.newCall(GET(url, headers)).awaitSuccess().inertiaProps<VideoProps>().embedUrl
            }
            videosFromEmbed(embedUrl, video.language.uppercase())
        }

        require(videoList.isNotEmpty()) { "Failed to fetch videos" }

        return videoList.sort()
    }

    private suspend fun videosFromEmbed(embedUrl: String, language: String): List<Video> {
        val iframeHeaders =
            headers
                .newBuilder()
                .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                .add("Referer", "$baseUrl/")
                .build()

        val iframe = client.newCall(GET(embedUrl, iframeHeaders)).awaitSuccess().useAsJsoup()
        val script = iframe.selectFirst("script:containsData(masterPlaylist)")!!.data().replace("\n", "\t")
        val playlistUrl = PLAYLIST_REGEX.find(script)!!.groupValues[1]
        val expires = EXPIRES_REGEX.find(script)!!.groupValues[1]
        val token = TOKEN_REGEX.find(script)!!.groupValues[1]

        val masterPlUrl = buildString {
            append(playlistUrl)
            append(if (playlistUrl.contains('?')) '&' else '?')
            append("h=1&token=")
            append(token)
            append("&expires=")
            append(expires)
        }
        val masterPl = client.newCall(GET(masterPlUrl, headers)).awaitSuccess().bodyString()

        return RENDITION_REGEX.findAll(masterPl).map { match ->
            var videoUrl = match.groupValues[0]
            val filename = match.groupValues[1]
            if (!filename.endsWith(".m3u8")) {
                videoUrl = videoUrl.replace("/playlist/$filename?", "/playlist/$filename.m3u8?")
            }
            Video(videoUrl, "${match.groupValues[2]} - $language", videoUrl)
        }.toList()
    }

    override fun videoListParse(response: Response): List<Video> = throw UnsupportedOperationException()

    // ============================= Utilities ==============================

    private inline fun <reified T> Response.inertiaProps(): T = useAsJsoup()
        .selectFirst("#app[data-page]")!!
        .attr("data-page")
        .parseAs<InertiaDto<T>>()
        .props

    override fun List<Video>.sort(): List<Video> {
        val quality = preferences.getString(PREF_QUALITY_KEY, PREF_QUALITY_DEFAULT)!!
        val language = preferences.getString(PREF_LANGUAGE_KEY, PREF_LANGUAGE_DEFAULT)!!

        return sortedWith(
            compareByDescending<Video> { it.quality.endsWith(language) }
                .thenByDescending { it.quality.contains(quality) }
                .thenByDescending { it.quality.substringBefore("p").toIntOrNull() ?: 0 },
        )
    }

    companion object {
        private const val PREF_QUALITY_KEY = "preferred_quality"
        private const val PREF_QUALITY_DEFAULT = "1080"

        private const val PREF_LANGUAGE_KEY = "preferred_language"
        private const val PREF_LANGUAGE_DEFAULT = "ITA"

        private val PLAYLIST_REGEX = Regex("""url: ?'(.*?)'""")
        private val EXPIRES_REGEX = Regex("""'expires': ?'(\d+)'""")
        private val TOKEN_REGEX = Regex("""'token': ?'([\w-]+)'""")
        private val RENDITION_REGEX = Regex("""https?://[^/]+/playlist/(.+)\?.*type=video&.*rendition=(\d+p?).*""")
    }

    // ============================== Settings ==============================

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context)
            .apply {
                key = PREF_QUALITY_KEY
                title = "Preferred quality"
                entries = arrayOf("1080p", "720p", "480p", "360p", "240p", "80p")
                entryValues = arrayOf("1080", "720", "480", "360", "240", "80")
                setDefaultValue(PREF_QUALITY_DEFAULT)
                summary = "%s"

                setOnPreferenceChangeListener { _, newValue ->
                    val selected = newValue as String
                    val index = findIndexOfValue(selected)
                    val entry = entryValues[index] as String
                    preferences.edit().putString(key, entry).commit()
                }
            }.also(screen::addPreference)

        ListPreference(screen.context)
            .apply {
                key = PREF_LANGUAGE_KEY
                title = "Preferred language"
                entries = arrayOf("Italiano", "Giapponese", "Inglese", "Cinese", "Coreano")
                entryValues = arrayOf("ITA", "JPN", "ENG", "CHN", "KOR")
                setDefaultValue(PREF_LANGUAGE_DEFAULT)
                summary = "%s"
            }.also(screen::addPreference)
    }
}
