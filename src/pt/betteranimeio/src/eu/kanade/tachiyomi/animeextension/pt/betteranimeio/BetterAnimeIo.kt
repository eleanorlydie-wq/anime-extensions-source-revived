package eu.kanade.tachiyomi.animeextension.pt.betteranimeio

import android.util.Base64
import aniyomi.lib.bloggerextractor.BloggerExtractor
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.multisrc.dooplay.DooPlay
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import keiyoushi.utils.bodyString
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.useAsJsoup
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Element
import java.text.SimpleDateFormat
import java.util.Locale

class BetterAnimeIo :
    DooPlay(
        "pt-BR",
        "BetterAnimeIo",
        "https://betteranime.io",
    ) {
    private val contentUrl = "$baseUrl/animes"

    private val bloggerExtractor by lazy { BloggerExtractor(client) }

    // ============================== Popular ===============================
    override fun popularAnimeSelector() = "div#featured-titles article.item div.poster"

    override fun popularAnimeRequest(page: Int): Request = GET(contentUrl, headers)

    // =============================== Latest ===============================
    override fun latestUpdatesSelector() = "div.items.full article.item div.poster"

    override fun latestUpdatesRequest(page: Int): Request = GET("$contentUrl/page/$page", headers)

    // =============================== Search ===============================
    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        if (query.isBlank()) {
            // The popular page has no second page.
            if (filters.none { it is UriPartFilter && it.state != 0 }) return latestUpdatesRequest(page)
            return super.searchAnimeRequest(page, query, filters)
        }

        val url = "$baseUrl/page/$page/".toHttpUrl().newBuilder()
            .addQueryParameter("s", query)
            .build()
        return GET(url, headers)
    }

    // ============================== Episodes ==============================
    override fun getSeasonEpisodes(season: Element): List<SEpisode> {
        val seasonName = season.selectFirst("span.se-t")?.text() ?: "1"
        return season.select(episodeListSelector()).mapNotNull { element ->
            runCatching {
                episodeFromElement(element, seasonName)
            }.onFailure { it.printStackTrace() }.getOrNull()
        }
    }

    override fun episodeFromElement(element: Element, seasonName: String): SEpisode = SEpisode.create().apply {
        val link = element.selectFirst(".episodiotitle a")!!
        val episodeText = link.text()
        val epNum = episodeText.substringBefore(" -").trim()

        episode_number = epNum.toFloatOrNull() ?: 0F
        name = "$episodeSeasonPrefix $seasonName x $epNum"
        setUrlWithoutDomain(link.attr("href"))

        element.selectFirst(".timeAgo[data-time]")?.attr("data-time")?.let { dateStr ->
            date_upload = parseIsoDate(dateStr)
        }
    }

    private fun parseIsoDate(dateStr: String): Long = try {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.getDefault())
            .parse(dateStr)?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    // ============================== Filters ===============================
    override fun genresListRequest(): Request = GET("$baseUrl/episodios/", headers)

    override fun genresListSelector() = "nav.genres ul.genres li a"

    // ============================ Video Links =============================
    override fun videoListParse(response: Response): List<Video> {
        val document = response.useAsJsoup()
        val players = document.select("ul#playeroptionsul li")
        return players.parallelCatchingFlatMapBlocking(::getPlayerVideos)
            .ifEmpty { throw Exception("Nenhum vídeo disponível neste episódio") }
    }

    private suspend fun getPlayerVideos(player: Element): List<Video> {
        val url = getPlayerUrl(player)
        return when {
            "jwplayer?source=" in url || "jwplayer/?source=" in url -> {
                val source = url.toHttpUrl().queryParameter("source") ?: return emptyList()
                bloggerExtractor.videosFromUrl(getBloggerUrl(source), headers)
            }
            else -> emptyList()
        }
    }

    // The source is the reversed token of a Blogger video in base64.
    private fun getBloggerUrl(source: String): String {
        if ("blogger.com" in source) return source
        val token = String(Base64.decode(source.replace(' ', '+'), Base64.DEFAULT)).reversed()
        return "https://www.blogger.com/video.g?token=$token"
    }

    private suspend fun getPlayerUrl(player: Element): String {
        val type = player.attr("data-type")
        val id = player.attr("data-post")
        val num = player.attr("data-nume")
        return client.newCall(GET("$baseUrl/wp-json/dooplayer/v2/$id/$type/$num", headers))
            .awaitSuccess()
            .bodyString()
            .substringAfter("\"embed_url\":\"")
            .substringBefore("\",")
            .replace("\\", "")
    }

    // ============================= Utilities ==============================
    override val prefQualityValues = arrayOf("360p", "720p", "1080p")
    override val prefQualityEntries = prefQualityValues

    // Best quality first when the preferred one is missing.
    override fun List<Video>.sort(): List<Video> {
        val quality = preferences.getString(videoSortPrefKey, videoSortPrefDefault)!!
        return sortedWith(
            compareByDescending<Video> { it.quality.contains(quality) }
                .thenByDescending { REGEX_QUALITY.find(it.quality)?.groupValues?.get(1)?.toIntOrNull() ?: 0 },
        )
    }

    companion object {
        private val REGEX_QUALITY = Regex("""(\d+)p""")
    }
}
