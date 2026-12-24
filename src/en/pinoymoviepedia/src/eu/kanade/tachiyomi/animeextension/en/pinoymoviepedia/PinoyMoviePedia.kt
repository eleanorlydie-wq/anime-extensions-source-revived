package eu.kanade.tachiyomi.animeextension.en.pinoymoviepedia

import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.mixdropextractor.MixDropExtractor
import aniyomi.lib.playlistutils.PlaylistUtils
import aniyomi.lib.voeextractor.VoeExtractor
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.multisrc.dooplay.DooPlay
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import okhttp3.FormBody
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Element
import java.net.URLEncoder

class PinoyMoviePedia :
    DooPlay(
        "en",
        "PinoyMoviePedia",
        "https://pinoymoviepedia.ru",
    ) {
    override val supportsLatest = false

    // ============================== Popular ===============================
    override fun popularAnimeRequest(page: Int) = GET("$baseUrl/ratings/page/$page", headers)

    override fun popularAnimeSelector() = latestUpdatesSelector()

    override fun popularAnimeNextPageSelector() = latestUpdatesNextPageSelector()

    override fun latestUpdatesRequest(page: Int) = GET("$baseUrl/ano/2024/page/$page", headers)

    override fun videoListSelector() = "li.dooplay_player_option" // ul#playeroptionsul

    override val episodeMovieText = "Movie"

    override val episodeSeasonPrefix = "Season"
    override val prefQualityTitle = "Preferred quality"

    private val doodExtractor by lazy { DoodExtractor(client) }
    private val mixDropExtractor by lazy { MixDropExtractor(client) }
    private val voeExtractor by lazy { VoeExtractor(client, headers) }
    private val playlistUtils by lazy { PlaylistUtils(client, headers) }

    // ============================ Video Links =============================
    override fun videoListParse(response: Response): List<Video> {
        val document = response.asJsoup()
        val players = document.select("ul#playeroptionsul li")
        return players.parallelCatchingFlatMapBlocking { player ->
            val name = player.selectFirst("span.title")!!.text()
            // admin-ajax is gone on this site, the page has the iframe of every player.
            val url = document.selectFirst("div#source-player-${player.attr("data-nume")} iframe.metaframe")
                ?.attr("abs:src")?.takeIf(String::isNotBlank)
                ?: getPlayerUrl(player)
                ?: return@parallelCatchingFlatMapBlocking emptyList<Video>()
            extractVideos(url, name)
        }.ifEmpty { throw Exception("No playable video found, the servers of this title are offline or not supported") }
    }

    private fun extractVideos(url: String, lang: String): List<Video> = when {
        DOOD_HOSTS.any { it in url } -> doodExtractor.videosFromUrl(url, lang)
        MIXDROP_HOSTS.any { it in url } -> mixDropExtractor.videosFromUrl(url, lang)
        "voe.sx" in url -> voeExtractor.videosFromUrl(url)
        "abstream" in url -> abstreamVideosFromUrl(url)
        else -> null
    } ?: emptyList()

    private fun abstreamVideosFromUrl(url: String): List<Video> {
        val page = client.newCall(GET(url, headers)).execute().use { it.body.string() }
        val playlistUrl = ABSTREAM_FILE_REGEX.find(page)?.groupValues?.get(1) ?: return emptyList()
        return playlistUtils.extractFromHls(
            playlistUrl,
            referer = "https://abstream.to/",
            videoNameGen = { "ABStream - $it" },
        )
    }

    private fun getPlayerUrl(player: Element): String? {
        val body = FormBody.Builder()
            .add("action", "doo_player_ajax")
            .add("post", player.attr("data-post"))
            .add("nume", player.attr("data-nume"))
            .add("type", player.attr("data-type"))
            .build()

        return client.newCall(POST("$baseUrl/wp-admin/admin-ajax.php", headers, body))
            .execute().body.string()
            .takeIf { "\"embed_url\":\"" in it }
            ?.substringAfter("\"embed_url\":\"")
            ?.substringBefore("\",")
            ?.replace("\\", "")
            ?.takeIf(String::isNotBlank)
    }

    // ============================== Filters ===============================
    override val fetchGenres = false

    override fun getFilterList() = PinoyMoviePediaFilters.FILTER_LIST

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        if (query.isNotBlank()) {
            return GET("$baseUrl/page/$page/?s=${URLEncoder.encode(query, "UTF-8")}", headers)
        }

        val genre = PinoyMoviePediaFilters.getSearchParameters(filters).genre
        if (genre.isBlank()) return popularAnimeRequest(page)
        return GET("$baseUrl/genre/$genre/page/$page", headers)
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        super.setupPreferenceScreen(screen) // Quality preference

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
    }

    // ============================= Utilities ==============================
    override fun String.toDate() = 0L

    override fun List<Video>.sort(): List<Video> {
        val quality = preferences.getString(prefQualityKey, prefQualityDefault)!!
        val server = preferences.getString(PREF_SERVER_KEY, PREF_SERVER_DEFAULT)!!
        return sortedWith(
            compareBy(
                { it.quality.contains(lang) },
                { it.quality.contains(server, true) },
                { it.quality.contains(quality) },
            ),
        ).reversed()
    }

    override val prefQualityValues = arrayOf("480p", "720p", "1080p")
    override val prefQualityEntries = prefQualityValues

    companion object {
        private const val PREF_SERVER_KEY = "preferred_server"
        private const val PREF_SERVER_DEFAULT = "DoodStream"
        private val SERVER_LIST = arrayOf("DoodStream", "MixDrop", "Voe", "ABStream")
        private val DOOD_HOSTS = listOf("dood", "playmogo", "myvidplay", "ds2play", "d000d")
        private val MIXDROP_HOSTS = listOf("mixdrop", "miiixdrop", "mxdrop")
        private val ABSTREAM_FILE_REGEX = Regex("""file:\s*"(https?://[^"]+\.m3u8[^"]*)"""")
    }
}
