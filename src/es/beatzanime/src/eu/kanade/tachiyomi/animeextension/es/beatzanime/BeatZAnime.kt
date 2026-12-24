package eu.kanade.tachiyomi.animeextension.es.beatzanime

import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import keiyoushi.utils.parseAs
import keiyoushi.utils.useAsJsoup
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder

class BeatZAnime : ParsedAnimeHttpSource() {

    override val name = "BeatZ Anime"

    override val baseUrl = "https://www.beatz-anime.net"

    override val lang = "es"

    override val supportsLatest = true

    // ============================== Popular ===============================
    // "Top 7 most viewed" marquee on the home page.
    // The marquee duplicates every card for CSS infinite-scroll animation,
    // so popularAnimeParse() deduplicates by href.

    override fun popularAnimeRequest(page: Int): Request = GET(baseUrl, headers)

    override fun popularAnimeSelector(): String = "article.top-views-card"

    override fun popularAnimeFromElement(element: Element): SAnime = SAnime.create().apply {
        val anchor = element.selectFirst("a.top-views-poster")!!
        setUrlWithoutDomain(anchor.attr("href"))
        thumbnail_url = anchor.selectFirst("img")?.attr("abs:src")
        title = element.selectFirst("h3.top-views-title")!!.text()
    }

    override fun popularAnimeParse(response: Response): AnimesPage {
        val animes = response.useAsJsoup()
            .select(popularAnimeSelector())
            .map { popularAnimeFromElement(it) }
            .distinctBy { it.url }
        return AnimesPage(animes, hasNextPage = false)
    }

    override fun popularAnimeNextPageSelector() = throw UnsupportedOperationException()

    // =============================== Latest ===============================

    override fun latestUpdatesRequest(page: Int): Request {
        val url = if (page > 1) "$baseUrl/index.php?pagina=$page" else "$baseUrl/"
        return GET(url, headers)
    }

    override fun latestUpdatesSelector(): String = ".row > div:has(a.titulo-largo)"

    override fun latestUpdatesFromElement(element: Element): SAnime = SAnime.create().apply {
        with(element.selectFirst("a.titulo-largo")!!) {
            setUrlWithoutDomain(attr("abs:href"))
            title = text()
        }
        // The cards show an episode still, the poster follows the address of the anime
        val slug = url.substringAfterLast("/").removeSuffix(".html")
        thumbnail_url = "$baseUrl/img/img-anime/$slug/$slug-port.jpg"
    }

    override fun latestUpdatesNextPageSelector(): String = "ul.pagination > li.active + li:not(.disabled)"

    // =============================== Search ===============================

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val url = "$baseUrl/lista-animes/".toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) addQueryParameter("buscar", query.trim())
            filters.filterIsInstance<UriPartFilter>().forEach { filter ->
                filter.getValue().takeIf(String::isNotEmpty)?.let { addQueryParameter(filter.param, it) }
            }
            if (page > 1) addQueryParameter("pagina", page.toString())
        }.build()
        return GET(url, headers)
    }

    override fun searchAnimeSelector(): String = "div.anime-card a.anime-card-link"

    override fun searchAnimeFromElement(element: Element): SAnime = SAnime.create().apply {
        setUrlWithoutDomain(element.attr("abs:href"))
        thumbnail_url = element.selectFirst("img.anime-poster")?.attr("abs:src")
        title = element.selectFirst(".anime-card-title")!!.text()
    }

    override fun searchAnimeNextPageSelector(): String = "a[rel=next]"

    // ============================== Filters ===============================

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        SourceFilter(),
        StatusFilter(),
        TypeFilter(),
    )

    // =========================== Anime Details ============================

    override fun animeDetailsParse(document: Document): SAnime = SAnime.create().apply {
        title = document.selectFirst("h1")!!.text()
        thumbnail_url = document.selectFirst("div.poster-card img")?.attr("abs:src")
        genre = document.select("nav.anime-genres a").joinToString { it.text() }
        status = document.selectFirst("a.poster-status").parseStatus()
        description = buildString {
            document.selectFirst("section.summary-scroll")?.let { summary ->
                append(summary.textNodes().map { it.text().trim() }.filter(String::isNotEmpty).joinToString("\n\n"))
                summary.selectFirst(".summary-meta")?.let { append("\n\n", it.text()) }
            }
            append("\n")
            document.select("div.detail-box dl > div").forEach { item ->
                append("\n", item.selectFirst("dt")?.text(), ": ", item.selectFirst("dd")?.text())
            }
        }.trim()
    }

    private fun Element?.parseStatus(): Int = when (this?.text()?.lowercase()) {
        "finalizado" -> SAnime.COMPLETED
        "en emisión", "en emsión" -> SAnime.ONGOING
        else -> SAnime.UNKNOWN
    }

    // ============================== Episodes ==============================

    override fun episodeListSelector(): String = throw UnsupportedOperationException()
    override fun episodeFromElement(element: Element): SEpisode = throw UnsupportedOperationException()

    // The anime page loads its file table from this address, as HTML inside JSON
    override fun episodeListRequest(anime: SAnime): Request {
        val url = "$baseUrl/pages-anime.php".toHttpUrl().newBuilder()
            .addQueryParameter("id", anime.url)
            .addQueryParameter("fragmento", "episodios")
            .build()
        return GET(url, headers)
    }

    /**
     * Parses the file table of the anime page.
     *
     * Each row has six cells:
     *   [0] display name | [1] format | [2] type label | [3] size
     *   [4] download anchor (a.btn-descarga-premium) | [5] copy button
     *
     * Only rows whose type cell reads "Video", or whose format is a known
     * playable extension (mkv / mp4), are included. Non-playable files such
     * as checksum archives are skipped — ExoPlayer cannot open them.
     *
     * The full absolute download URL is stored in episode.url so that
     * getVideoList() can return a Video object without an extra HTTP call.
     */
    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = Jsoup.parseBodyFragment(response.parseAs<FragmentDto>().html, baseUrl)
        val rows = document.select("table tbody tr")
        if (rows.isEmpty()) return emptyList()

        val episodes = mutableListOf<SEpisode>()

        rows.forEachIndexed { index, row ->
            val cells = row.select("td")
            if (cells.size < 5) return@forEachIndexed

            val format = cells[1].text().lowercase()
            val typeLabel = cells[2].text().lowercase()

            val isPlayable = typeLabel == "video" || PLAYABLE_FORMATS.any { format == it }
            if (!isPlayable) return@forEachIndexed

            val fileUrl = cells[4].selectFirst("a.btn-descarga-premium")
                ?.attr("abs:href")
                ?.takeIf { it.isNotBlank() }
                ?: return@forEachIndexed

            // text() is more robust than ownText() for cells whose content is
            // a plain whitespace-padded text node with no child elements.
            val rawName = cells[0].text()
                .takeIf { it.isNotBlank() }
                ?: URLDecoder.decode(
                    fileUrl.substringAfterLast("/").substringBeforeLast("."),
                    "UTF-8",
                ).trim()

            // Try SxxExx first (e.g. "S01E22"), then bare Exx (e.g. "E01"),
            // then a trailing integer (e.g. "Episode 5"), then fall back to
            // the row index so every entry always has a valid episode number.
            val epNumber = EPISODE_SXX_EXX_REGEX.find(rawName)?.groupValues?.get(1)?.toFloatOrNull()
                ?: EPISODE_EXX_REGEX.find(rawName)?.groupValues?.get(1)?.toFloatOrNull()
                ?: EPISODE_TRAILING_INT_REGEX.find(rawName)?.groupValues?.get(1)?.toFloatOrNull()
                ?: (index + 1).toFloat()

            episodes.add(
                SEpisode.create().apply {
                    name = rawName
                    url = fileUrl
                    episode_number = epNumber
                    scanlator = cells[3].text()
                },
            )
        }

        return episodes.reversed()
    }

    // ============================ Video Links =============================

    /**
     * episode.url is the full absolute direct-download URL stored during
     * episodeListParse(). No extra HTTP call is required — wrap it in a Video.
     *
     * The Host header is intentionally omitted: OkHttp derives it from the URL
     * automatically, and setting it manually can cause it to appear twice,
     * breaking the request on some CDN configurations.
     */
    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val fileUrl = episode.url
        val qualityLabel = (RESOLUTION_REGEX.find(episode.name) ?: RESOLUTION_REGEX.find(fileUrl))?.value
            ?: fileUrl.substringAfterLast(".").uppercase()

        val videoHeaders = headersBuilder().apply {
            add("Accept", "video/webm,video/ogg,video/*;q=0.9,application/ogg;q=0.7,audio/*;q=0.6,*/*;q=0.5")
            add("Referer", "$baseUrl/")
        }.build()

        return listOf(Video(fileUrl, qualityLabel, fileUrl, videoHeaders))
    }

    override fun videoListSelector() = throw UnsupportedOperationException()
    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()
    override fun videoUrlParse(document: Document) = throw UnsupportedOperationException()

    // ========================= Data classes / companion ===================

    @Serializable
    private class FragmentDto(val html: String)

    companion object {
        private val PLAYABLE_FORMATS = setOf("mp4", "mkv")

        // Episode number extraction — tried in order of specificity.

        /** Matches SxxExx patterns, e.g. "S01E22" → captures "22". */
        private val EPISODE_SXX_EXX_REGEX = Regex("""[Ss]\d+[Ee](\d+)""")

        /** Matches bare Exx patterns, e.g. "E01" → captures "1". */
        private val EPISODE_EXX_REGEX = Regex("""(?<![Ss]\d{1,4})[Ee](\d+)""")

        /** Matches a trailing integer in the name, e.g. "Episode 5" → captures "5". */
        private val EPISODE_TRAILING_INT_REGEX = Regex("""(\d+)\s*$""")

        private val RESOLUTION_REGEX = Regex("""\d{3,4}p""", RegexOption.IGNORE_CASE)
    }
}
