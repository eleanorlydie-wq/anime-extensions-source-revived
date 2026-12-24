package eu.kanade.tachiyomi.animeextension.ar.anime4up

import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.gdriveplayerextractor.GdrivePlayerExtractor
import aniyomi.lib.megamaxmultiserver.MegaMaxMultiServer
import aniyomi.lib.mp4uploadextractor.Mp4uploadExtractor
import aniyomi.lib.okruextractor.OkruExtractor
import aniyomi.lib.streamwishextractor.StreamWishExtractor
import aniyomi.lib.uqloadextractor.UqloadExtractor
import aniyomi.lib.vidbomextractor.VidBomExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import eu.kanade.tachiyomi.animeextension.ar.anime4up.extractors.SharedExtractor
import eu.kanade.tachiyomi.animeextension.ar.anime4up.extractors.VidYardExtractor
import eu.kanade.tachiyomi.animeextension.ar.anime4up.extractors.VnxPlayerExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMap
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.parallelMapNotNullBlocking
import keiyoushi.utils.parseAs
import kotlinx.serialization.Serializable
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class Anime4Up :
    ParsedAnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "Anime4Up"

    override val baseUrl = "https://animee4up.com"

    override val lang = "ar"

    override val supportsLatest = false

    private val preferences by getPreferencesLazy()

    override fun headersBuilder() = super.headersBuilder().add("Referer", "$baseUrl/")

    // ============================== Popular ===============================
    override fun popularAnimeRequest(page: Int) = GET("$baseUrl/%d9%82%d8%a7%d8%a6%d9%85%d8%a9-%d8%a7%d9%84%d8%a7%d9%86%d9%85%d9%8a/" + if (page > 1) "page/$page/" else "", headers)

    override fun popularAnimeSelector() = "div.anime-grid div.anime-card-poster > div.hover"

    override fun popularAnimeFromElement(element: Element) = SAnime.create().apply {
        element.selectFirst("img")!!.run {
            thumbnail_url = absUrl("src")
            title = attr("alt")
        }
        setUrlWithoutDomain(element.selectFirst("a")!!.attr("href"))
    }

    override fun popularAnimeNextPageSelector() = ".pagination a.next"

    // =============================== Latest ===============================
    override fun latestUpdatesRequest(page: Int) = throw UnsupportedOperationException()
    override fun latestUpdatesSelector() = throw UnsupportedOperationException()
    override fun latestUpdatesFromElement(element: Element) = throw UnsupportedOperationException()
    override fun latestUpdatesNextPageSelector() = throw UnsupportedOperationException()

    // =============================== Search ===============================
    override fun getFilterList() = Anime4UpFilters.FILTER_LIST

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        if (query.isNotBlank()) {
            val url = baseUrl.toHttpUrl().newBuilder()
                .addQueryParameter("search_param", "animes")
                .addQueryParameter("s", query)
                .build()
            return GET(url, headers)
        }

        return with(Anime4UpFilters.getSearchParameters(filters)) {
            val url = when {
                genre.isNotBlank() -> "$baseUrl/anime-genre/${genre.removeSuffix("/")}/"
                type.isNotBlank() -> "$baseUrl/anime-type/$type/"
                else -> return popularAnimeRequest(page)
            }
            GET(if (page > 1) "$url?page=$page" else url, headers)
        }
    }

    override fun searchAnimeFromElement(element: Element) = popularAnimeFromElement(element)
    override fun searchAnimeNextPageSelector() = popularAnimeNextPageSelector()
    override fun searchAnimeSelector() = popularAnimeSelector()

    // =========================== Anime Details ============================
    override fun animeDetailsParse(document: Document) = SAnime.create().apply {
        val doc = document // Shortcut

        thumbnail_url = doc.selectFirst("img.thumbnail")!!.attr("src")
        title = doc.selectFirst("h1.anime-details-title")!!.text()
        // Genres + useful info
        genre = doc.select("ul.anime-genres > li > a, div.anime-info > a[href*=/anime-type/]").eachText().joinToString()

        description = buildString {
            // Additional info
            doc.select("div.anime-info").eachText().forEach {
                append("$it\n")
            }
            // Description
            doc.selectFirst("p.anime-story")?.text()?.also {
                append("\n$it")
            }
        }

        doc.selectFirst("div.anime-info:contains(حالة الأنمي)")?.text()?.also {
            status = when {
                it.contains("يعرض الان", true) -> SAnime.ONGOING
                it.contains("مكتمل", true) -> SAnime.COMPLETED
                else -> SAnime.UNKNOWN
            }
        }
    }

    // ============================== Episodes ==============================
    // Newest first, split over pages of 48
    override fun episodeListParse(response: Response): List<SEpisode> {
        val episodes = mutableListOf<SEpisode>()
        val visited = mutableSetOf(response.request.url.toString())
        var page: Document? = response.asJsoup()
        while (page != null) {
            page.select(episodeListSelector()).mapTo(episodes, ::episodeFromElement)
            page = page.selectFirst(popularAnimeNextPageSelector())?.absUrl("href")
                ?.takeIf { it.isNotEmpty() && visited.add(it) }
                ?.let { client.newCall(GET(it, headers)).execute().asJsoup() }
        }
        return episodes.distinctBy { it.url }
    }

    override fun episodeListSelector() = "#episodesList div.ep_num > a"

    override fun episodeFromElement(element: Element) = SEpisode.create().apply {
        setUrlWithoutDomain(element.attr("href"))
        name = element.text()
        episode_number = name.substringAfterLast(" ").toFloatOrNull() ?: 0F
    }

    @Serializable
    private class ServerLink(val play: String)

    override fun videoListParse(response: Response): List<Video> {
        val document = response.asJsoup()
        val episodeUrl = response.request.url
        val episodeId = document.select("script:containsData(episodeId)")
            .firstNotNullOfOrNull { EPISODE_ID_REGEX.find(it.data())?.groupValues?.get(1) }
            ?: throw Exception("لا توجد سيرفرات متاحة لهذه الحلقة")

        // The page only lists server ids, each one is turned into its embed url by this request
        val linkUrl = episodeUrl.newBuilder().addQueryParameter("a4sl_media", "1").build()
        val linkHeaders = headersBuilder()
            .set("Referer", episodeUrl.toString())
            .set("Accept", "application/json")
            .build()

        return document.select("#episode-servers li[data-watch]")
            .parallelMapNotNullBlocking { server ->
                runCatching {
                    val body = FormBody.Builder()
                        .add("ep", episodeId)
                        .add("kind", "watch")
                        .add("id", server.attr("data-watch"))
                        .build()
                    val link = client.newCall(POST(linkUrl.toString(), linkHeaders, body)).awaitSuccess()
                        .parseAs<ServerLink>().play
                    link to (server.selectFirst(".watch-server-name")?.text() ?: "")
                }.getOrNull()
            }
            .distinctBy { it.first }
            .parallelCatchingFlatMapBlocking { (url, name) -> extractVideos(url, name) }
            .ifEmpty { throw Exception("لا توجد سيرفرات متاحة لهذه الحلقة") }
    }

    private val uqloadExtractor by lazy { UqloadExtractor(client) }
    private val doodExtractor by lazy { DoodExtractor(client) }
    private val gdriveplayerExtractor by lazy { GdrivePlayerExtractor(client) }
    private val megaMaxMultiServer by lazy { MegaMaxMultiServer(client, headers) }
    private val mp4uploadExtractor by lazy { Mp4uploadExtractor(client) }
    private val okruExtractor by lazy { OkruExtractor(client) }
    private val sharedExtractor by lazy { SharedExtractor(client) }
    private val streamwishExtractor by lazy { StreamWishExtractor(client, headers) }
    private val vidbomExtractor by lazy { VidBomExtractor(client) }
    private val vidyardExtractor by lazy { VidYardExtractor(client, headers) }
    private val vnxPlayerExtractor by lazy { VnxPlayerExtractor(client, headers) }
    private val voeExtractor by lazy { VoeExtractor(client, headers) }

    private suspend fun extractVideos(url: String, name: String): List<Video> = when {
        VnxPlayerExtractor.handles(url) -> vnxPlayerExtractor.videosFromUrl(url, name)

        url.contains("megamax") && url.contains("/iframe/") -> {
            megaMaxMultiServer.extractUrls(url).parallelCatchingFlatMap { extractVideos(it.url, it.name) }
        }

        url.contains("drive.google") -> {
            val embedUrlG = "https://gdriveplayer.to/embed2.php?link=$url"
            gdriveplayerExtractor.videosFromUrl(embedUrlG, "GdrivePlayer", headers)
        }

        url.contains("vidyard") -> vidyardExtractor.videosFromUrl(url)

        url.contains("ok.ru") -> okruExtractor.videosFromUrl(url)

        url.contains("mp4upload") -> mp4uploadExtractor.videosFromUrl(url, headers)

        url.contains("uqload") -> uqloadExtractor.videosFromUrl(url)

        url.contains("voe") -> voeExtractor.videosFromUrl(url)

        url.contains("shared") -> sharedExtractor.videosFromUrl(url)?.let(::listOf)

        DOOD_REGEX.containsMatchIn(url) -> doodExtractor.videosFromUrl(url, "Dood mirror")

        VIDBOM_REGEX.containsMatchIn(url) -> vidbomExtractor.videosFromUrl(url)

        STREAMWISH_REGEX.containsMatchIn(url) -> streamwishExtractor.videosFromUrl(url) { "Mirror: $it" }

        else -> null
    } ?: emptyList()

    override fun videoListSelector() = throw UnsupportedOperationException()
    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()
    override fun videoUrlParse(document: Document) = throw UnsupportedOperationException()

    // ============================== Settings ==============================
    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_QUALITY_KEY
            title = PREF_QUALITY_TITLE
            entries = PREF_QUALITY_ENTRIES
            entryValues = PREF_QUALITY_VALUES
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

    // ============================= Utilities ==============================
    override fun List<Video>.sort(): List<Video> {
        val quality = preferences.getString(PREF_QUALITY_KEY, PREF_QUALITY_DEFAULT)!!

        return sortedByDescending { it.quality.contains(quality, true) }
    }

    companion object {
        private val EPISODE_ID_REGEX = Regex("""episodeId\s*=\s*(\d+)""")
        private val VIDBOM_REGEX = Regex("(?:v[aie]d[bp][aoe]?m|myvii?d|segavid|v[aei]{1,2}dshar[er]?)\\.(?:com|net|org|xyz)(?::\\d+)?/(?:embed[/-])?([A-Za-z0-9]+)")
        private val DOOD_REGEX = Regex("((?:do*d(?:stream)?|playmogo)\\.(?:com?|watch|to|s[ho]|cx|la|w[sf]|pm|re|yt|stream))/[de]/([0-9a-zA-Z]+)")
        private val STREAMWISH_REGEX = Regex("((?:streamwish|anime7u|animezd|ajmidyad|khadhnayad|yadmalik|hayaatieadhab)\\.(?:com|to|sbs))/(?:e/|v/|f/)?([0-9a-zA-Z]+)")

        private const val PREF_QUALITY_KEY = "preferred_quality"
        private const val PREF_QUALITY_TITLE = "Preferred quality"
        private const val PREF_QUALITY_DEFAULT = "1080p"
        private val PREF_QUALITY_ENTRIES = arrayOf("1080p", "720p", "480p", "360p", "dood")
        private val PREF_QUALITY_VALUES = PREF_QUALITY_ENTRIES
    }
}
