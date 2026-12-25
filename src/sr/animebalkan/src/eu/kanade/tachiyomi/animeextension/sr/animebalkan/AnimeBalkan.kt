package eu.kanade.tachiyomi.animeextension.sr.animebalkan

import aniyomi.lib.googledriveextractor.GoogleDriveExtractor
import aniyomi.lib.okruextractor.OkruExtractor
import eu.kanade.tachiyomi.animeextension.sr.animebalkan.extractors.MailRuExtractor
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.multisrc.animestream.AnimeStream
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.awaitSuccess
import keiyoushi.utils.parallelCatchingFlatMap
import keiyoushi.utils.parseAs
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class AnimeBalkan :
    AnimeStream(
        "sr",
        "AnimeBalkan",
        "https://animebalkan.org",
    ) {
    // The pages are empty shells, the site fills them from this API
    private val apiUrl = "$baseUrl/api"

    override val dateFormatter by lazy {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    // ============================== Popular ===============================
    override fun popularAnimeRequest(page: Int) = GET("$apiUrl/animes?sort=views&page=$page", headers)

    override fun popularAnimeParse(response: Response) = searchAnimeParse(response)

    // =============================== Latest ===============================
    override fun latestUpdatesRequest(page: Int) = GET("$apiUrl/animes?sort=latest&page=$page", headers)

    override fun latestUpdatesParse(response: Response) = searchAnimeParse(response)

    // =============================== Search ===============================
    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
        if (query.startsWith(PREFIX_SEARCH)) {
            val path = query.removePrefix(PREFIX_SEARCH)
            if (!path.startsWith("anime/")) throw Exception("Unsupported url")
            val anime = SAnime.create().apply { url = "/$path" }
            val details = animeDetailsParse(client.newCall(animeDetailsRequest(anime)).awaitSuccess())
            return AnimesPage(listOf(details), false)
        }

        return super.getSearchAnime(page, query, filters)
    }

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val url = "$apiUrl/animes/advanced-search".toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) addQueryParameter("search", query.trim())
            AnimeBalkanFilters.getSearchParameters(filters).forEach { (name, value) ->
                addQueryParameter(name, value)
            }
            addQueryParameter("page", page.toString())
            addQueryParameter("limit", "30")
        }

        return GET(url.build(), headers)
    }

    override fun searchAnimeParse(response: Response): AnimesPage = response.parseAs<CatalogDto>().toAnimesPage(baseUrl)

    // ============================== Filters ===============================
    override val fetchFilters = false

    override fun getFilterList() = AnimeBalkanFilters.FILTER_LIST

    // =========================== Anime Details ============================
    override fun getAnimeUrl(anime: SAnime) = baseUrl + anime.url

    override fun animeDetailsRequest(anime: SAnime): Request {
        val slug = anime.url.trim('/').substringAfterLast('/')
        return GET("$apiUrl/animes/$slug", headers)
    }

    override fun animeDetailsParse(response: Response): SAnime = response.parseAs<AnimeDto>().toSAnime(baseUrl)

    // ============================== Episodes ==============================
    override fun episodeListRequest(anime: SAnime) = animeDetailsRequest(anime)

    override fun episodeListParse(response: Response): List<SEpisode> {
        val anime = response.parseAs<AnimeDto>()
        return anime.episodes
            .map { it.toSEpisode(anime.slug, dateFormatter) }
            .sortedByDescending { it.episode_number }
    }

    // The site's episode pages are numbered, the saved address only leads to the anime
    override fun getEpisodeUrl(episode: SEpisode) = getAnimeUrl(episode.getAnime())

    private fun SEpisode.getAnime() = SAnime.create().also {
        val slug = url.substringAfter("?anime=", "").ifEmpty { animeSlugOf(url.trim('/')) }
        it.url = "/anime/$slug/"
    }

    // ============================ Video Links =============================
    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val episodeSlug = episode.url.substringBefore("?").trim('/')
        val anime = try {
            client.newCall(animeDetailsRequest(episode.getAnime())).awaitSuccess().parseAs<AnimeDto>()
        } catch (e: HttpException) {
            // An older saved address does not always name its anime
            throw if (e.code == 404) Exception(EPISODE_NOT_FOUND) else e
        }
        val id = anime.episodes
            .firstOrNull { it.slug == episodeSlug }
            ?.id
            ?: throw Exception(EPISODE_NOT_FOUND)

        return client.newCall(GET("$apiUrl/episodes/$id", headers)).awaitSuccess()
            .parseAs<EpisodePageDto>()
            .servers
            .parallelCatchingFlatMap { getVideoList(it.url, it.name) }
            .ifEmpty { throw Exception("Nijedan server trenutno nema video za ovu epizodu") }
            .sort()
    }

    private val gdriveExtractor by lazy { GoogleDriveExtractor(client, headers) }
    private val mailruExtractor by lazy { MailRuExtractor(client, headers) }
    private val okruExtractor by lazy { OkruExtractor(client) }

    override suspend fun getVideoList(url: String, name: String): List<Video> = when {
        "ok.ru" in url -> okruExtractor.videosFromUrl(url)

        "mail.ru" in url -> mailruExtractor.videosFromUrl(url)

        "google.com" in url -> {
            val id = if ("/d/" in url) {
                url.substringAfter("/d/").substringBefore("/")
            } else {
                url.substringAfter("id=").substringBefore("&")
            }
            gdriveExtractor.videosFromUrl(id, name)
        }

        // Server AB, a plain mp4 file on the site's own host
        "animebalkan" in url -> listOf(Video(url, name, url))

        else -> emptyList()
    }

    override val prefQualityValues = listOf("1080p", "720p", "480p", "360p", "240p")

    companion object {
        private const val EPISODE_NOT_FOUND = "Epizoda nije pronađena, osvežite listu epizoda"
    }
}
