package eu.kanade.tachiyomi.animeextension.id.animeindo

import android.util.Log
import aniyomi.lib.dailymotionextractor.DailymotionExtractor
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.filemoonextractor.FilemoonExtractor
import aniyomi.lib.gdriveplayerextractor.GdrivePlayerExtractor
import aniyomi.lib.mp4uploadextractor.Mp4uploadExtractor
import aniyomi.lib.okruextractor.OkruExtractor
import aniyomi.lib.streamtapeextractor.StreamTapeExtractor
import aniyomi.lib.streamwishextractor.StreamWishExtractor
import aniyomi.lib.vidguardextractor.VidGuardExtractor
import aniyomi.lib.vidhideextractor.VidHideExtractor
import aniyomi.lib.youruploadextractor.YourUploadExtractor
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.multisrc.animestream.AnimeStream
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.awaitSuccess
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonRequestBody
import keiyoushi.utils.useAsJsoup
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class AnimeIndo :
    AnimeStream(
        "id",
        "AnimeIndo",
        "https://animeindo.skin",
    ) {

    // ============================== Popular ===============================
    override fun popularAnimeRequest(page: Int) = GET("$baseUrl/browse?sort=view&page=$page")

    // =============================== Latest ===============================
    override fun latestUpdatesRequest(page: Int) = GET("$baseUrl/browse?sort=created_at&page=$page")

    // =============================== Search ===============================
    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        // The site answers 404 to a slash or a percent sign in the search path
        val search = query.replace(PATH_BREAKING_REGEX, " ").trim()
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            if (search.isEmpty()) addPathSegment("browse") else addPathSegment("search").addPathSegment(search)
            filters.filterIsInstance<AnimeIndoFilters.UrlFilter>().forEach {
                val value = it.toQueryPart()
                if (value.isNotEmpty()) addQueryParameter(it.param, value)
            }
            addQueryParameter("page", page.toString())
        }.build()
        return GET(url.toString())
    }

    override fun searchAnimeSelector() = "div.relative.group.overflow-hidden"

    override fun searchAnimeFromElement(element: Element) = SAnime.create().apply {
        val anchor = element.selectFirst("a")!!
        setUrlWithoutDomain(anchor.attr("href"))
        title = element.selectFirst("h3")!!.text()
        thumbnail_url = element.selectFirst("img")?.getImageUrl()
    }

    override fun searchAnimeNextPageSelector() = "button[dusk=nextPage]"

    // ============================== Filters ===============================
    override val fetchFilters = false

    override fun getFilterList(): AnimeFilterList = AnimeIndoFilters.getFilterList()

    // =========================== Anime Details ============================
    // Site was redesigned (Laravel/Livewire + Tailwind); none of the AnimeStream
    // theme's default selectors (h1.entry-title, div.info-content, div.thumb > img,
    // .entry-content[itemprop=description], etc.) exist anymore, so the inherited
    // animeDetailsParse() threw a NullPointerException on every `!!` selectFirst.
    // Verified against live markup on 2026-07-13, e.g.:
    //   <h1 class="text-3xl ... line-clamp-1 hidden lg:block">Dragon Ball Daima</h1>
    //   <meta property="og:image" content="https://image.tmdb.org/t/p/w1280.../x.jpg"/>
    //   <p class="text-gray-400 mt-3">Mysteriously transformed into mini versions...</p>
    //   <a href="https://animeindo.skin/genre/comedy" ...>Comedy</a>
    // No "Status"/"Studio" field exists anywhere on the current detail page.
    override fun animeDetailsParse(document: Document): SAnime = SAnime.create().apply {
        setUrlWithoutDomain(document.location())
        val heading = document.selectFirst("h1")!!
        title = heading.text()
        // og:image is a wide backdrop, the poster stands next to the title
        thumbnail_url = heading.parent()?.previousElementSibling()?.selectFirst("img")?.getImageUrl()
            ?: document.selectFirst("meta[property=og:image]")?.attr("content")
        genre = document.select("a[href*=/genre/]").eachText().joinToString()
        description = document.selectFirst("p.text-gray-400.mt-3")?.text()
        status = SAnime.UNKNOWN
    }

    override fun parseStatus(statusString: String?): Int = when (statusString?.trim()?.lowercase()) {
        "finished airing" -> SAnime.COMPLETED
        "currently airing" -> SAnime.ONGOING
        else -> SAnime.UNKNOWN
    }

    // ============================== Episodes ==============================
    override fun episodeListSelector() = "div.relative.group:has(> a[href*=/episode/])"

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.useAsJsoup()
        // Movies have no episode cards: their own page holds the player.
        if (document.selectFirst(WATCH_SELECTOR) != null) {
            return listOf(
                SEpisode.create().apply {
                    setUrlWithoutDomain(document.location())
                    name = "Movie"
                    episode_number = 1F
                },
            )
        }

        // The page only holds the first season.
        val seasons = document.select("button[wire:click^=updateSeason]")
        val pages = if (seasons.size > 1) getSeasonPages(document, seasons) else listOf(document)
        return pages.flatMap { it.select(episodeListSelector()) }.map(::episodeFromElement).asReversed()
    }

    private fun getSeasonPages(document: Document, seasons: List<Element>): List<Document> {
        val snapshot = document.selectFirst("[wire:snapshot*=season-component]")!!.attr("wire:snapshot")
        val components = seasons.map { season ->
            val id = season.attr("wire:click").substringAfter("'").substringBefore("'")
            LivewireComponentDto(
                snapshot = snapshot,
                updates = emptyMap(),
                calls = listOf(LivewireCallDto(path = "", method = "updateSeason", params = listOf(id))),
            )
        }
        val token = document.selectFirst("meta[name=csrf-token]")!!.attr("content")
        val livewireHeaders = headers.newBuilder()
            .set("Referer", "$baseUrl/")
            .set("X-Livewire", "")
            .build()
        val body = LivewireRequestDto(token, components).toJsonRequestBody()
        return client.newCall(POST("$baseUrl/livewire/update", livewireHeaders, body)).execute()
            .parseAs<LivewireResponseDto>()
            .components
            .map { Jsoup.parseBodyFragment(it.effects.html, baseUrl) }
    }

    override fun episodeFromElement(element: Element) = SEpisode.create().apply {
        setUrlWithoutDomain(element.selectFirst("a")!!.attr("abs:href"))
        val labels = element.select("div.text-xs > span").eachText()
        name = listOfNotNull(
            labels.joinToString(" - ").ifBlank { null },
            element.selectFirst("h3")?.text(),
        ).joinToString(": ")
        episode_number = labels.lastOrNull()?.filter { it.isDigit() || it == '.' }?.toFloatOrNull() ?: 0F
    }

    // ============================ Video Links =============================
    private val mp4uploadExtractor by lazy { Mp4uploadExtractor(client) }
    private val gdrivePlayerExtractor by lazy { GdrivePlayerExtractor(client) }
    private val streamTapeExtractor by lazy { StreamTapeExtractor(client) }
    private val yourUploadExtractor by lazy { YourUploadExtractor(client) }
    private val okruExtractor by lazy { OkruExtractor(client) }
    private val dailymotionExtractor by lazy { DailymotionExtractor(client, headers) }
    private val doodExtractor by lazy { DoodExtractor(client) }
    private val filemoonExtractor by lazy { FilemoonExtractor(client) }
    private val streamWishExtractor by lazy { StreamWishExtractor(client, headers) }
    private val vidGuardExtractor by lazy { VidGuardExtractor(client) }
    private val vidHideExtractor by lazy { VidHideExtractor(client, headers) }

    override fun videoListParse(response: Response): List<Video> {
        val document = response.useAsJsoup()
        val servers = document.select(WATCH_SELECTOR)
            .firstOrNull()
            ?.attr("wire:snapshot")
            ?.let { SERVER_REGEX.findAll(it).map { m -> m.groupValues[1] to m.groupValues[2].replace("\\/", "/") }.toList() }
            .orEmpty()

        return servers.parallelCatchingFlatMapBlocking { (label, embedUrl) ->
            val embed = client.newCall(GET(embedUrl, headers)).awaitSuccess().useAsJsoup()
            val source = embed.selectFirst("video source[src]")?.attr("abs:src")
            if (source != null) {
                val quality = QUALITY_REGEX.find(source)?.value?.takeIf { it !in label }
                listOf(Video(source, listOfNotNull(label, quality).joinToString(" - "), source, headers))
            } else {
                val iframe = embed.selectFirst("iframe[src]")?.attr("abs:src") ?: return@parallelCatchingFlatMapBlocking emptyList()
                getVideoList(iframe, label.lowercase())
            }
        }
    }

    override suspend fun getVideoList(url: String, name: String): List<Video> = with(name) {
        when {
            url.contains("streamtape") || contains("streamtape") -> streamTapeExtractor.videoFromUrl(url)?.let(::listOf).orEmpty()

            url.contains("mp4upload") || contains("mp4") -> mp4uploadExtractor.videosFromUrl(url, headers)

            url.contains("yourupload") || contains("yourupload") -> yourUploadExtractor.videoFromUrl(url, headers)

            url.contains("ok.ru") -> okruExtractor.videosFromUrl(url)

            url.contains("dailymotion") -> dailymotionExtractor.videosFromUrl(url)

            DOOD_HOSTS.any { it in url } -> doodExtractor.videosFromUrl(url)

            FILEMOON_HOSTS.any { it in url } -> filemoonExtractor.videosFromUrl(url, "Byse - ")

            STREAMWISH_HOSTS.any { it in url } -> streamWishExtractor.videosFromUrl(url)

            VIDGUARD_HOSTS.any { it in url } -> vidGuardExtractor.videosFromUrl(url)

            url.contains("vidhide") -> vidHideExtractor.videosFromUrl(url)

            contains("gdrive") -> {
                val gdriveUrl = when {
                    baseUrl in url -> "https:" + url.toHttpUrl().queryParameter("data")!!
                    else -> url
                }
                gdrivePlayerExtractor.videosFromUrl(gdriveUrl, "Gdrive", headers)
            }

            else -> {
                // just to detect video hosts easily
                Log.i("AnimeIndo", "Unrecognized at getVideoList => Name -> $name || URL => $url")
                emptyList()
            }
        }
    }

    companion object {
        private const val WATCH_SELECTOR = "[wire:snapshot*=watch-component]"

        private val DOOD_HOSTS = listOf("dood", "d0o0d", "myvidplay", "playmogo")
        private val FILEMOON_HOSTS = listOf("byse", "filemoon", "sunrong")
        private val STREAMWISH_HOSTS = listOf("streamwish", "obeywish", "ghbrisk")
        private val VIDGUARD_HOSTS = listOf("vidguard", "listeamed")

        private val PATH_BREAKING_REGEX = Regex("[/%]+")
        private val QUALITY_REGEX = Regex("""\d{3,4}p""")
        private val SERVER_REGEX = Regex("""\{"label":"([^"]+)","type":"[^"]*","link":"([^"]+)"\}""")
    }
}
