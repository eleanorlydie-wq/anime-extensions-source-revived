package eu.kanade.tachiyomi.animeextension.ar.arabseed

import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.streamwishextractor.StreamWishExtractor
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
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.awaitSuccess
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.parseAs
import keiyoushi.utils.useAsJsoup
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class ArabSeed :
    ParsedAnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "عرب سيد"

    // TODO: Check frequency of url changes to potentially
    // add back overridable baseurl preference
    override val baseUrl = "https://myseed.sbs"

    override val lang = "ar"

    override val supportsLatest = false

    override fun headersBuilder() = super.headersBuilder().add("Referer", "$baseUrl/")

    private val preferences by getPreferencesLazy()

    // ============================== Popular ===============================
    override fun popularAnimeSelector() = "a.movie__block"

    override fun popularAnimeRequest(page: Int) = GET("$baseUrl/movies/" + if (page > 1) "page/$page/" else "", headers)

    override fun popularAnimeParse(response: Response): AnimesPage {
        val page = super.popularAnimeParse(response)
        return AnimesPage(page.animes.distinctBy { it.url }, page.hasNextPage)
    }

    override fun popularAnimeFromElement(element: Element) = SAnime.create().apply {
        setUrlWithoutDomain(element.attr("href"))
        title = element.attr("title").ifEmpty { element.selectFirst("h3")!!.text() }
        thumbnail_url = element.selectFirst("div.post__image img")?.let { img ->
            img.attr("abs:data-src").ifEmpty { img.attr("abs:src") }
        }
    }

    override fun popularAnimeNextPageSelector() = ".page-numbers a.next"

    // ============================== Episode ===============================
    override fun episodeListSelector() = "ul.episodes__list li a"

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.useAsJsoup()
        val episodes = document.select(episodeListSelector()).map(::episodeFromElement)
        if (episodes.isEmpty()) {
            return SEpisode.create().apply {
                setUrlWithoutDomain(document.location())
                name = "مشاهدة"
            }.let(::listOf)
        }

        // Long seasons show their first episodes only, with a button that loads the rest
        val seasonId = document.selectFirst("div.load__more__episodes[data-id]")?.attr("data-id")
            ?: return episodes.reversed()
        return (episodes + moreEpisodes(document, seasonId, episodes.size)).distinctBy { it.url }.reversed()
    }

    private fun moreEpisodes(document: Document, seasonId: String, offset: Int): List<SEpisode> {
        val csrfToken = document.csrfToken() ?: return emptyList()
        val episodes = mutableListOf<SEpisode>()
        do {
            val body = FormBody.Builder()
                .add("season_id", seasonId)
                .add("offset", (offset + episodes.size).toString())
                .add("csrf_token", csrfToken)
                .build()
            val season = client.newCall(POST(document.resolve("/season__episodes/"), document.ajaxHeaders(), body))
                .execute()
                .parseAs<SeasonEpisodesDto>()
            val page = Jsoup.parseBodyFragment(season.html).select("li a[href]").map(::episodeFromElement)
            episodes += page
        } while (season.hasMore && page.isNotEmpty())
        return episodes
    }

    override fun episodeFromElement(element: Element) = SEpisode.create().apply {
        setUrlWithoutDomain(element.attr("href"))
        name = element.text()
        episode_number = EPISODE_NUMBER_REGEX.find(name)?.groupValues?.get(1)?.toFloatOrNull() ?: 0F
    }

    // ============================ Video Links =============================
    override fun videoListParse(response: Response): List<Video> {
        val doc = response.useAsJsoup()
        val watchUrl = doc.selectFirst("a.watch__btn")?.attr("abs:href") ?: throw Exception(NO_VIDEO_MESSAGE)
        val element = client.newCall(GET(watchUrl, headers)).execute().useAsJsoup()
        return videosFromElement(element).ifEmpty { throw Exception(NO_VIDEO_MESSAGE) }
    }

    override fun videoListSelector() = "div.servers__list li[data-server]"

    // Each server has one embed per quality, handed out by the site on request
    private fun videosFromElement(document: Document): List<Video> {
        val csrfToken = document.csrfToken() ?: throw Exception(NO_VIDEO_MESSAGE)
        val servers = document.select(videoListSelector())
        val qualities = document.select("ul.qualities__list li[data-quality]").eachAttr("data-quality")
            .ifEmpty { servers.eachAttr("data-qu").distinct() }

        return servers.flatMap { server -> qualities.map { server to it } }
            .parallelCatchingFlatMapBlocking { (server, quality) ->
                val body = FormBody.Builder()
                    .add("post_id", server.attr("data-post"))
                    .add("quality", quality)
                    .add("server", server.attr("data-server"))
                    .add("csrf_token", csrfToken)
                    .build()
                val embedUrl = client.newCall(POST(document.resolve("/get__watch__server/"), document.ajaxHeaders(), body))
                    .awaitSuccess()
                    .parseAs<WatchServerDto>()
                    .server
                    ?: return@parallelCatchingFlatMapBlocking emptyList()
                getVideosFromUrl(document.resolve(embedUrl), "${quality}p")
            }
    }

    // The POST requests go to the domain that served the page, as they do not survive a redirect
    private fun Document.resolve(path: String) = location().toHttpUrl().resolve(path)!!.toString()

    private fun Document.csrfToken() = CSRF_TOKEN_REGEX.find(html())?.groupValues?.get(1)

    private fun Document.ajaxHeaders(): Headers = headersBuilder()
        .set("Referer", location())
        .set("X-Requested-With", "XMLHttpRequest")
        .build()

    private val doodExtractor by lazy { DoodExtractor(client) }
    private val streamwishExtractor by lazy { StreamWishExtractor(client, headers) }
    private val voeExtractor by lazy { VoeExtractor(client, headers) }

    private suspend fun getVideosFromUrl(url: String, quality: String): List<Video> = when {
        // The site's own server: a page that frames a player with a plain <source>
        "/vids.php" in url || "reviewtech" in url || "reviewrate" in url -> {
            var player = client.newCall(GET(url, headers)).awaitSuccess().useAsJsoup()
            if (player.selectFirst("source[src]") == null) {
                val frameUrl = player.selectFirst("iframe[src]")!!.attr("abs:src")
                player = client.newCall(GET(frameUrl, headers)).awaitSuccess().useAsJsoup()
            }
            val videoUrl = player.selectFirst("source[src]")!!.attr("abs:src")
            val videoHeaders = headersBuilder().set("Referer", player.resolve("/")).build()
            listOf(Video(videoUrl, "MySeed - $quality", videoUrl, videoHeaders))
        }

        "dood" in url -> doodExtractor.videosFromUrl(url, quality)

        "fviplions" in url || "wish" in url -> streamwishExtractor.videosFromUrl(url) { "StreamWish - $quality $it" }

        "voe.sx" in url -> voeExtractor.videosFromUrl(url, "$quality ")

        else -> null
    } ?: emptyList()

    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()
    override fun videoUrlParse(document: Document) = throw UnsupportedOperationException()

    override fun List<Video>.sort(): List<Video> {
        val quality = preferences.getString(PREF_QUALITY_KEY, PREF_QUALITY_DEFAULT)!!
        return sortedWith(
            compareByDescending<Video> { it.quality.contains(quality) }
                .thenByDescending { QUALITY_REGEX.find(it.quality)?.groupValues?.get(1)?.toIntOrNull() ?: 0 },
        )
    }

    // =============================== Search ===============================
    override fun searchAnimeFromElement(element: Element) = popularAnimeFromElement(element)
    override fun searchAnimeNextPageSelector() = popularAnimeNextPageSelector()
    override fun searchAnimeSelector() = popularAnimeSelector()

    override fun searchAnimeParse(response: Response): AnimesPage {
        val page = super.searchAnimeParse(response)
        // Search results have no pagination links: a page past the last one is empty
        val isTextSearch = response.request.url.queryParameter("word") != null
        val hasNextPage = if (isTextSearch) page.animes.isNotEmpty() else page.hasNextPage
        return AnimesPage(page.animes.distinctBy { it.url }, hasNextPage)
    }

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val url = if (query.isNotBlank()) {
            "$baseUrl/find/".toHttpUrl().newBuilder().apply {
                addQueryParameter("word", query)
                if (page > 1) addQueryParameter("page_number", page.toString())
            }.build().toString()
        } else {
            val filterList = if (filters.isEmpty()) getFilterList() else filters
            val typeFilter = filterList.find { it is TypeFilter } as TypeFilter
            val category = typeFilter.toUriPart()
            if (category.isEmpty()) throw Exception("اختر فلتر")

            "$baseUrl/category/$category" + if (page > 1) "page/$page/" else ""
        }
        return GET(url, headers)
    }

    // =========================== Anime Details ============================
    override fun animeDetailsParse(document: Document) = SAnime.create().apply {
        thumbnail_url = document.selectFirst("img.poster-img")?.attr("abs:src")
        title = document.selectFirst("h1.post__name")!!
            .text()
            .replace(TRANSLATED_SUFFIX_REGEX, "").replace("فيلم ", "")
        genre = document.select("ul.info__area__ul > li:has(div.title__kit:contains(نوع العرض)) ul.tags__list a")
            .eachText().joinToString()
        description = document.selectFirst("div.post__story")?.text()
        // Series are listed by the pages of their episodes, which carry the episode list
        status = when {
            document.selectFirst(episodeListSelector()) != null -> SAnime.UNKNOWN
            else -> SAnime.COMPLETED
        }
    }

    // ============================== Filters ===============================
    override fun getFilterList() = AnimeFilterList(
        AnimeFilter.Header("الفلترات مش هتشتغل لو بتبحث او وهي فاضيه"),
        TypeFilter(),
    )

    private open class UriPartFilter(displayName: String, val vals: Array<Pair<String, String>>) : AnimeFilter.Select<String>(displayName, vals.map { it.first }.toTypedArray()) {
        fun toUriPart() = vals[state].second
    }

    private class TypeFilter :
        UriPartFilter(
            "نوع الفلم",
            arrayOf(
                Pair("أختر", ""),
                Pair("افلام عربي", "arabic-movies/"),
                Pair("افلام اجنبى", "foreign-movies/"),
                Pair("افلام اسيوية", "asian-movies/"),
                Pair("افلام هندى", "indian-movies/"),
                Pair("افلام تركية", "turkish-movies/"),
                Pair("افلام انيميشن", "animation-movies/"),
                Pair("افلام كلاسيكيه", "%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%83%d9%84%d8%a7%d8%b3%d9%8a%d9%83%d9%8a%d9%87/"),
                Pair("افلام مدبلجة", "dubbed-movies/"),
                Pair("افلام Netfilx", "netflix/netflix-movies/"),
                Pair("مسلسلات عربي", "arabic-series/"),
                Pair("مسلسلات اجنبي", "foreign-series/"),
                Pair("مسلسلات تركيه", "turkish-series/"),
                Pair("برامج تلفزيونية", "%d8%a8%d8%b1%d8%a7%d9%85%d8%ac-%d8%aa%d9%84%d9%81%d8%b2%d9%8a%d9%88%d9%86%d9%8a%d8%a9/"),
                Pair("مسلسلات كرتون", "cartoon-series/"),
                Pair("مسلسلات رمضان 2019", "$RAMADAN_PATH/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2019/"),
                Pair("مسلسلات رمضان 2020", "$RAMADAN_PATH/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2020-hd/"),
                Pair("مسلسلات رمضان 2021", "$RAMADAN_PATH/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2021/"),
                Pair("مسلسلات Netfilx", "netflix/netflix-series/"),
            ),
        )

    // =============================== Latest ===============================
    override fun latestUpdatesNextPageSelector() = throw UnsupportedOperationException()
    override fun latestUpdatesFromElement(element: Element): SAnime = throw UnsupportedOperationException()
    override fun latestUpdatesRequest(page: Int): Request = throw UnsupportedOperationException()
    override fun latestUpdatesSelector(): String = throw UnsupportedOperationException()

    // =============================== Preferences ===============================
    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val videoQualityPref = ListPreference(screen.context).apply {
            key = PREF_QUALITY_KEY
            title = PREF_QUALITY_TITLE
            entries = PREF_QUALITY_ENTRIES
            entryValues = PREF_QUALITY_VALUES
            setDefaultValue(PREF_QUALITY_DEFAULT)
            summary = "%s"
        }
        screen.addPreference(videoQualityPref)
    }

    // ============================= Utilities ==============================
    companion object {
        private const val RAMADAN_PATH = "%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86"

        private val TRANSLATED_SUFFIX_REGEX = Regex("""\s+مترجمة?$""")
        private val EPISODE_NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)\D*$""")
        private val CSRF_TOKEN_REGEX = Regex("""csrf__token['"]?\s*:\s*['"]([^'"]+)""")

        private val QUALITY_REGEX = Regex("""(\d+)p""")

        private const val NO_VIDEO_MESSAGE = "لا توجد سيرفرات تعمل حالياً"

        private const val PREF_QUALITY_KEY = "preferred_quality"
        private const val PREF_QUALITY_TITLE = "Preferred quality"
        private const val PREF_QUALITY_DEFAULT = "1080"
        private val PREF_QUALITY_ENTRIES = arrayOf("1080p", "720p", "480p", "360p")
        private val PREF_QUALITY_VALUES by lazy {
            PREF_QUALITY_ENTRIES.map { it.substringBefore("p") }.toTypedArray()
        }
    }
}
