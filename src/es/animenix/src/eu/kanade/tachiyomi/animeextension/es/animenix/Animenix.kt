package eu.kanade.tachiyomi.animeextension.es.animenix

import android.content.SharedPreferences
import androidx.preference.PreferenceScreen
import aniyomi.lib.filemoonextractor.FilemoonExtractor
import aniyomi.lib.okruextractor.OkruExtractor
import aniyomi.lib.streamwishextractor.StreamWishExtractor
import aniyomi.lib.universalextractor.UniversalExtractor
import aniyomi.lib.vidguardextractor.VidGuardExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import aniyomi.lib.youruploadextractor.YourUploadExtractor
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.multisrc.animestream.AnimeStream
import eu.kanade.tachiyomi.multisrc.animestream.AnimeStreamFilters
import eu.kanade.tachiyomi.network.GET
import keiyoushi.utils.addListPreference
import keiyoushi.utils.delegate
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.tryParse
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.text.SimpleDateFormat
import java.util.Locale

class Animenix :
    AnimeStream(
        "es",
        "Animenix",
        "https://animenix.com",
    ) {

    override val preferences by getPreferencesLazy()

    override val prefQualityDefault = "1080p"
    override val prefQualityValues = listOf("1080p", "720p", "480p", "360p")

    companion object {
        private const val PREF_SERVER_KEY = "preferred_server"
        private const val PREF_SERVER_DEFAULT = "Voe"
        private val SERVER_LIST = listOf(
            "Voe",
            "VidGuard",
            "YourUpload",
            "Okru",
            "Filemoon",
            "StreamWish",
        )
    }

    override val dateFormatter by lazy { SimpleDateFormat("d 'de' MMMM, yyyy", Locale("es")) }

    // ============================== Popular ===============================
    override fun popularAnimeRequest(page: Int) = animeListRequest(page, listOf("order" to "popular"))

    // =============================== Latest ===============================
    override fun latestUpdatesRequest(page: Int) = animeListRequest(page, listOf("order" to "update"))

    // =============================== Search ===============================
    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        if (query.isEmpty()) {
            return animeListRequest(page, filters.filterIsInstance<UrlFilter>().map { it.param to it.toQueryPart() })
        }

        val url = "$baseUrl/page/$page/".toHttpUrl().newBuilder()
            .addQueryParameter("s", query)
            .build()
        return GET(url.toString(), headers)
    }

    // The list ignores the "page" parameter
    private fun animeListRequest(page: Int, params: List<Pair<String, String>>): Request {
        val path = if (page > 1) "page/$page/" else ""
        val url = "$animeListUrl/$path".toHttpUrl().newBuilder().apply {
            params.filter { it.second.isNotEmpty() }.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        return GET(url.toString(), headers)
    }

    // The text search still has the theme's own cards
    override fun searchAnimeSelector() = "article.animenix-anime-card > a.animenix-card-inner, div.listupd article a.tip"

    override fun searchAnimeFromElement(element: Element) = SAnime.create().apply {
        setUrlWithoutDomain(element.attr("abs:href"))
        title = element.attr("title")
        thumbnail_url = element.selectFirst("img")?.getImageUrl()
    }

    override fun searchAnimeNextPageSelector() = "a.next.page-numbers"

    // ============================== Filters ===============================
    override val filtersSelector = "form.animenix-filter-form select.animenix-filter-select"

    private class UrlFilter(val param: String, name: String, vals: Array<Pair<String, String>>) : AnimeStreamFilters.QueryPartFilter(name, vals)

    override fun getFilterList(): AnimeFilterList {
        if (!AnimeStreamFilters.filterInitialized() || AnimeStreamFilters.filterElements.isEmpty()) {
            return AnimeFilterList(AnimeFilter.Header(filtersMissingWarning))
        }

        return AnimeFilterList(
            AnimeStreamFilters.filterElements.map { select ->
                val options = select.select("option").map { it.text() to it.attr("value") }.toTypedArray()
                // The first option holds the name, such as "Género: Todos"
                UrlFilter(select.attr("name"), options.first().first.substringBefore(":"), options)
            },
        )
    }

    // =========================== Anime Details ============================
    override val animeDetailsSelector = "div.animenix-details-info-box"
    override val animeTitleSelector = "h1.animenix-anime-main-title"
    override val animeThumbnailSelector = "img.animenix-poster-img"
    override val animeGenresSelector = "span.animenix-chip-genre"
    override val animeDescriptionSelector = "p.animenix-anime-synopsis-text"
    override val animeAdditionalInfoSelector = "div.cell-text:contains(Tipo), div.cell-text:contains(Año)"

    override val animeStatusText = "Estado"
    override val animeArtistText = "Estudio"

    override fun Element.getInfo(text: String) = selectFirst("div.cell-text:contains($text) > span.cell-value")?.text()
        ?.takeIf { it != "AnimeNix Studio" } // shown when the studio is not known

    override fun parseStatus(statusString: String?) = when (statusString?.lowercase()) {
        "en emisión" -> SAnime.ONGOING
        "finalizado" -> SAnime.COMPLETED
        else -> super.parseStatus(statusString)
    }

    // ============================== Episodes ==============================
    // The site sorts by date, which mixes episodes added on the same day
    override fun episodeListParse(response: Response) = super.episodeListParse(response).sortedByDescending { it.episode_number }

    override fun episodeListSelector() = "div.animenix-table-body > a.animenix-table-row"

    override fun episodeFromElement(element: Element) = SEpisode.create().apply {
        setUrlWithoutDomain(element.attr("abs:href"))
        name = element.selectFirst("span.ep-row-title")!!.text()
        episode_number = getEpisodeNumber(element.selectFirst("span.row-num-text")?.text().orEmpty())
        date_upload = dateFormatter.tryParse(element.selectFirst("span.ep-row-date")?.text())
    }

    // ============================ Video Links =============================
    override fun videoListSelector() = "button.animenix-cinema-server-btn[data-embed]"

    override fun videoListParse(response: Response): List<Video> = super.videoListParse(response)
        .ifEmpty { throw Exception("Ningún servidor compatible respondió para este episodio") }

    override suspend fun getHosterUrl(element: Element): String = Jsoup.parse(element.attr("data-embed"), baseUrl)
        .selectFirst("iframe")!!
        .attr("abs:src")

    private val voeExtractor by lazy { VoeExtractor(client, headers) }
    private val vidGuardExtractor by lazy { VidGuardExtractor(client) }
    private val youruploadExtractor by lazy { YourUploadExtractor(client) }
    private val filemoonExtractor by lazy { FilemoonExtractor(client) }
    private val okruExtractor by lazy { OkruExtractor(client) }
    private val streamWishExtractor by lazy { StreamWishExtractor(headers = headers, client = client) }
    private val universalExtractor by lazy { UniversalExtractor(client) }

    override suspend fun getVideoList(url: String, name: String): List<Video> = when {
        url.contains("voe") -> voeExtractor.videosFromUrl(url)
        url.contains("vgfplay") || url.contains("vembed") || url.contains("vidguard") || url.contains("listeamed") ->
            vidGuardExtractor.videosFromUrl(url)
        url.contains("yourupload") -> youruploadExtractor.videoFromUrl(url, headers)
        url.contains("mega.nz") -> emptyList() // encrypted, the WebView never finds a video
        url.contains("filemoon") -> filemoonExtractor.videosFromUrl(url)
        url.contains("ok.ru") -> okruExtractor.videosFromUrl(url)
        url.contains("wishembed") || url.contains("cdnwish") || url.contains("flaswish") ||
            url.contains("sfastwish") || url.contains("streamwish") || url.contains("asnwish") ->
            streamWishExtractor.videosFromUrl(url)
        else -> universalExtractor.videosFromUrl(url, headers)
    }

    private val SharedPreferences.serverPref by preferences.delegate(PREF_SERVER_KEY, PREF_SERVER_DEFAULT)

    // ============================= Utilities ==============================
    override fun List<Video>.sort(): List<Video> {
        val quality = preferences.videoSortPref
        val server = preferences.serverPref
        return sortedWith(
            compareByDescending<Video> { it.quality.contains(server, true) }
                .thenByDescending { it.quality.contains(quality) },
        )
    }

    // ============================== Settings ==============================
    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        super.setupPreferenceScreen(screen) // Quality preference

        screen.addListPreference(
            key = PREF_SERVER_KEY,
            title = "Preferred server",
            entries = SERVER_LIST,
            entryValues = SERVER_LIST,
            default = PREF_SERVER_DEFAULT,
            summary = "%s",
        )
    }
}
