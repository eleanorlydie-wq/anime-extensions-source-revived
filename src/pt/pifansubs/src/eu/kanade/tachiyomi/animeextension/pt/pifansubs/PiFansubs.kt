package eu.kanade.tachiyomi.animeextension.pt.pifansubs

import aniyomi.lib.vidhideextractor.VidHideExtractor
import eu.kanade.tachiyomi.animeextension.pt.pifansubs.extractors.BlembedExtractor
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.multisrc.dooplay.DooPlay
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class PiFansubs :
    DooPlay(
        "pt-BR",
        "Pi Fansubs",
        "https://pifansubs.club",
    ) {

    override fun headersBuilder() = super.headersBuilder()
        .add("Accept-Language", "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7")

    override val prefQualityValues = arrayOf("360p", "480p", "720p", "1080p")
    override val prefQualityEntries = prefQualityValues

    // ============================== Popular ===============================
    override fun popularAnimeSelector(): String = "div#featured-titles div.poster"

    override fun popularAnimeParse(response: Response): AnimesPage {
        val document = response.asJsoup()
        // The genres are on the same page.
        genresListParse(document).takeIf { it.isNotEmpty() }?.let { genresArray = it }
        return AnimesPage(document.select(popularAnimeSelector()).map(::popularAnimeFromElement), false)
    }

    // =============================== Search ===============================
    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        if (query.isBlank()) {
            // The popular page has no second page.
            if (filters.none { it is UriPartFilter && it.state != 0 }) return GET("$baseUrl/series-de-tv/page/$page", headers)
            return super.searchAnimeRequest(page, query, filters)
        }

        val url = "$baseUrl/page/$page/".toHttpUrl().newBuilder()
            .addQueryParameter("s", query)
            .build()
        return GET(url, headers)
    }

    // ============================ Video Links =============================
    override fun videoListParse(response: Response): List<Video> {
        val document = response.asJsoup()
        val players = document.select("div.source-box:not(#source-player-trailer) iframe")
        return players.map(::getPlayerUrl).parallelCatchingFlatMapBlocking(::getPlayerVideos).ifEmpty {
            // Episodes that are only for members have a banner in place of the player.
            if (document.selectFirst("div.source-box a[href*=pifansubs.plus]") != null) {
                throw Exception("Episódio exclusivo para membros do PiFansubs Plus")
            }
            throw Exception("Nenhum vídeo disponível neste episódio")
        }
    }

    private fun getPlayerUrl(player: Element): String = player.attr("data-src").ifEmpty { player.attr("src") }.let {
        when {
            !it.startsWith("http") -> "https:" + it
            else -> it
        }
    }

    private val vidHideExtractor by lazy { VidHideExtractor(client, headers) }
    private val blembedExtractor by lazy { BlembedExtractor(client, headers) }

    private suspend fun getPlayerVideos(url: String): List<Video> = when {
        "https://vidhide" in url -> vidHideExtractor.videosFromUrl(url)
        "https://blembed" in url -> blembedExtractor.videosFromUrl(url)
        "fsst.online" in url || "incvideo" in url -> incVideoVideos(url)
        else -> emptyList()
    }

    private fun incVideoVideos(url: String): List<Video> {
        val page = client.newCall(GET(url, headers)).execute().use { it.body.string() }
        val file = INC_FILE_REGEX.find(page)?.groupValues?.get(1) ?: return emptyList()
        val playerHeaders = headers.newBuilder().set("Referer", "https://incvideo1.online/").build()
        return file.split(",[").map { it.removePrefix("[") }.mapNotNull { entry ->
            // Videos with a single quality have no "[360p]" in front of the link.
            val quality = entry.substringBefore("]", "").ifEmpty {
                INC_QUALITY_REGEX.find(entry)?.groupValues?.get(1) ?: "Default"
            }
            val videoUrl = entry.substringAfter("]").trimEnd('/', ',')
            if (!videoUrl.startsWith("http")) return@mapNotNull null
            Video(videoUrl, "IncVideo - $quality", videoUrl, playerHeaders)
        }
    }

    // =========================== Anime Details ============================
    override fun Document.getDescription(): String = select("$additionalInfoSelector p")
        .eachText()
        .joinToString("\n\n") + "\n"

    // =============================== Latest ===============================
    // The featured titles are repeated on every page of the series list.
    override fun latestUpdatesSelector() = "div.content article:not([id*=featured]) > div.poster"

    override fun latestUpdatesRequest(page: Int) = GET("$baseUrl/episodios/page/$page", headers)

    // ============================== Filters ===============================
    override fun genresListSelector() = "nav.genres ul.genres li a"

    companion object {
        private val INC_FILE_REGEX = Regex("""file:\s*"([^"]+)"""")
        private val INC_QUALITY_REGEX = Regex("""_(\d+p)\.mp4""")
    }
}
