package eu.kanade.tachiyomi.animeextension.de.movie4k

import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import aniyomi.lib.streamtapeextractor.StreamTapeExtractor
import aniyomi.lib.streamwishextractor.StreamWishExtractor
import aniyomi.lib.vidaraextractor.VidaraExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import eu.kanade.tachiyomi.animeextension.de.movie4k.extractors.StreamZExtractor
import eu.kanade.tachiyomi.animeextension.de.movie4k.extractors.VidozaExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response

class Movie4k :
    AnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "Movie4k"

    override val baseUrl = "https://movie4k.stream"

    // The site serves its API from its own address
    private val apiUrl = baseUrl

    override val lang = "de"

    override val supportsLatest = false

    private val preferences by getPreferencesLazy()

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
    }

    override fun popularAnimeRequest(page: Int): Request = GET("$apiUrl/data/browse/?lang=2&keyword=&year=&rating=&votes=&genre=&country=&cast=&directors=&type=movies&order_by=trending&page=$page", headers = Headers.headersOf("if-none-match", ""))

    override fun popularAnimeParse(response: Response): AnimesPage {
        val responseString = response.body.string()
        return parsePopularAnimeJson(responseString)
    }

    private fun parsePopularAnimeJson(jsonLine: String?): AnimesPage {
        val jsonData = jsonLine ?: return AnimesPage(emptyList(), false)
        val jObject = json.decodeFromString<JsonObject>(jsonData)
        val pager = jObject["pager"]!!.jsonObject
        val lastPage = pager.jsonObject["endPage"]!!.jsonPrimitive.int
        val page = pager.jsonObject["currentPage"]!!.jsonPrimitive.int
        val hasNextPage = page < lastPage
        val array = jObject["movies"]!!.jsonArray
        val animeList = mutableListOf<SAnime>()
        for (item in array) {
            val anime = SAnime.create()
            anime.title = item.jsonObject["title"]!!.jsonPrimitive.content
            val animeId = item.jsonObject["_id"]!!.jsonPrimitive.content
            anime.setUrlWithoutDomain("$apiUrl/data/watch/?_id=$animeId")
            anime.thumbnail_url = item.jsonObject.poster()
            animeList.add(anime)
        }
        return AnimesPage(animeList, hasNextPage)
    }

    // episodes

    override fun episodeListRequest(anime: SAnime): Request = GET(apiUrl + anime.url, headers = Headers.headersOf("if-none-match", ""))

    override fun episodeListParse(response: Response): List<SEpisode> {
        val responseString = response.body.string()
        return parseEpisodePage(responseString)
    }

    private fun parseEpisodePage(jsonLine: String?): List<SEpisode> {
        val jsonData = jsonLine ?: return mutableListOf()
        val jObject = json.decodeFromString<JsonObject>(jsonData)
        val episodeList = mutableListOf<SEpisode>()
        if (jObject["tv"]!!.jsonPrimitive.int == 1) {
            val array = jObject["streams"]!!.jsonArray.distinctBy { it.jsonObject["e"] }.sortedBy { it.jsonObject["e"]!!.jsonPrimitive.int }
            for (item in array) {
                val episode = SEpisode.create()
                val id = jObject["_id"]!!.jsonPrimitive.content
                episode.episode_number = item.jsonObject["e"]!!.jsonPrimitive.float
                val epNumString = if (episode.episode_number % 1F == 0F) episode.episode_number.toInt().toString() else episode.episode_number.toString()
                val season = jObject["s"]!!.jsonPrimitive.content
                episode.name = "Staffel $season Folge $epNumString"
                episode.setUrlWithoutDomain("$apiUrl/data/watch/?_id=$id&e=$epNumString")
                episodeList.add(episode)
            }
        } else {
            val episode = SEpisode.create().apply {
                episode_number = 1F
                name = "Film"
                val id = jObject["_id"]!!.jsonPrimitive.content
                setUrlWithoutDomain("$apiUrl/data/watch/?_id=$id")
            }
            episodeList.add(episode)
        }
        return episodeList.reversed()
    }

    // Video Extractor

    override fun videoListRequest(episode: SEpisode): Request {
        val url = episode.url.replace("&e=${episode.episode_number.toInt()}", "")
        return GET(apiUrl + url, headers = Headers.headersOf("if-none-match", "", "e", episode.episode_number.toInt().toString()))
    }

    override fun videoListParse(response: Response): List<Video> {
        val limit = if (preferences.getBoolean("limit_qualities", true)) {
            15
        } else {
            null
        }
        return videosFromElement(response, limit)
    }

    private fun videosFromElement(response: Response, limit: Int?): List<Video> {
        val jObject = json.decodeFromString<JsonObject>(response.body.string())
        val episode = response.request.header("e").takeIf { jObject["tv"]!!.jsonPrimitive.int == 1 }
        val hosterSelection = preferences.getStringSet("hoster_selection", HOSTER_KEYS.toSet())!!

        // Newest links are at the end; the same file is listed under several mirror addresses
        val links = jObject["streams"]!!.jsonArray.map { it.jsonObject }
            .filter { episode == null || it["e"]?.jsonPrimitive?.content == episode }
            .mapNotNull { it["stream"]?.jsonPrimitive?.content }
            .map { if (it.startsWith("http")) it else "https:$it" }
            .filter { hosterKey(it) in hosterSelection }
            .asReversed()
            .distinctBy { it.substringAfter("://").substringAfter("/").substringBefore("?") }

        if (links.isEmpty()) throw Exception("None of the selected hosts has this title")

        return links.take(limit ?: links.size).parallelCatchingFlatMapBlocking { link ->
            when (hosterKey(link)) {
                "stape" -> listOfNotNull(StreamTapeExtractor(client).videoFromUrl(link, "Streamtape"))
                "voe" -> VoeExtractor(client, headers).videosFromUrl(link)
                "vidara" -> VidaraExtractor(client, headers).videosFromUrl(link)
                "streamruby" -> {
                    // Only the player page has the video, and only with the address of the site
                    val url = "https://streamruby.com/embed-" + link.substringAfterLast("/").substringBefore(".").removePrefix("embed-") + ".html"
                    StreamWishExtractor(client, headersBuilder().set("Referer", "$baseUrl/").build())
                        .videosFromUrl(url) { "StreamRuby - $it" }
                }
                "vidoza" -> listOfNotNull(VidozaExtractor(client).videoFromUrl(link, "Vidoza"))
                "streamz" -> {
                    val url = if (link.contains("//streamcrypt.net")) {
                        client.newCall(GET(link)).execute().use { it.request.url.toString() }
                    } else {
                        link
                    }
                    listOfNotNull(StreamZExtractor(client).videoFromUrl(url, "StreamZ"))
                }
                else -> emptyList()
            }
        }.ifEmpty { throw Exception("No player of this title works at the moment") }
    }

    private fun hosterKey(link: String): String? {
        val host = link.substringAfter("://").substringBefore("/").lowercase()
        return when {
            host.startsWith("streamtape") -> "stape"
            host.startsWith("streamz") || host.startsWith("streamcrypt") -> "streamz"
            host.startsWith("vidara") -> "vidara"
            host.startsWith("streamruby") -> "streamruby"
            "vidoza" in host -> "vidoza"
            host.startsWith("voe.") || VOE_MIRRORS.any { host.startsWith(it) } -> "voe"
            else -> null
        }
    }

    override fun List<Video>.sort(): List<Video> {
        val hoster = preferences.getString("preferred_hoster", null)
            ?.substringAfter("://")?.substringBefore(".")
        if (hoster != null) {
            val newList = mutableListOf<Video>()
            var preferred = 0
            for (video in this) {
                if (video.quality.contains(hoster, ignoreCase = true)) {
                    newList.add(preferred, video)
                    preferred++
                } else {
                    newList.add(video)
                }
            }
            return newList
        }
        return this
    }

    // Search

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request = GET(
        "$apiUrl/data/browse/?lang=2&year=&rating=&votes=&genre=&country=&cast=&directors=&type=&order_by=&page=$page".toHttpUrl()
            .newBuilder()
            .addQueryParameter("keyword", query)
            .build()
            .toString(),
        headers = Headers.headersOf("if-none-match", ""),
    )

    override fun searchAnimeParse(response: Response): AnimesPage {
        val responseString = response.body.string()
        return parseSearchAnimeJson(responseString)
    }

    private fun parseSearchAnimeJson(jsonLine: String?): AnimesPage {
        val jsonData = jsonLine ?: return AnimesPage(emptyList(), false)
        val jObject = json.decodeFromString<JsonObject>(jsonData)
        val pager = jObject["pager"]!!.jsonObject
        val lastPage = pager.jsonObject["endPage"]!!.jsonPrimitive.int
        val page = pager.jsonObject["currentPage"]!!.jsonPrimitive.int
        val hasNextPage = page < lastPage
        val array = jObject["movies"]!!.jsonArray
        val animeList = mutableListOf<SAnime>()
        for (item in array) {
            val anime = SAnime.create()
            anime.title = item.jsonObject["title"]!!.jsonPrimitive.content
            val animeId = item.jsonObject["_id"]!!.jsonPrimitive.content
            anime.setUrlWithoutDomain("$apiUrl/data/watch/?_id=$animeId")
            anime.thumbnail_url = item.jsonObject.poster()
            animeList.add(anime)
        }
        return AnimesPage(animeList, hasNextPage)
    }

    // Films have an empty season poster, some titles have no poster at all
    private fun JsonObject.poster() = (text("poster_path_season") ?: text("poster_path"))
        ?.let { "https://image.tmdb.org/t/p/w300$it" }

    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull?.ifBlank { null }

    // Details

    override fun animeDetailsRequest(anime: SAnime): Request = GET(apiUrl + anime.url, headers = Headers.headersOf("if-modified-since", ""))

    override fun animeDetailsParse(response: Response): SAnime {
        val responseString = response.body.string()
        return parseAnimeDetailsParseJson(responseString)
    }

    private fun parseAnimeDetailsParseJson(jsonLine: String?): SAnime {
        val anime = SAnime.create()
        val jsonData = jsonLine ?: return anime
        val jObject = json.decodeFromString<JsonObject>(jsonData)
        anime.title = jObject.jsonObject["title"]!!.jsonPrimitive.content
        anime.description = jObject.text("storyline") ?: jObject.text("overview")
        anime.genre = jObject.text("genres")
        anime.thumbnail_url = jObject.poster()
        return anime
    }

    // Latest

    override fun latestUpdatesRequest(page: Int): Request = throw UnsupportedOperationException()

    override fun latestUpdatesParse(response: Response): AnimesPage = throw UnsupportedOperationException()

    // Preferences

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val hosterPref = ListPreference(screen.context).apply {
            key = "preferred_hoster"
            title = "Standard-Hoster"
            entries = HOSTER_NAMES
            entryValues = arrayOf("https://streamtape.com", "https://voe.sx", "https://streamz.ws", "https://vidoza.net", "https://vidara.to", "https://streamruby.com")
            setDefaultValue("https://streamtape.com")
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }
        val subSelection = MultiSelectListPreference(screen.context).apply {
            key = "hoster_selection"
            title = "Hoster auswählen"
            entries = HOSTER_NAMES
            entryValues = HOSTER_KEYS
            setDefaultValue(HOSTER_KEYS.toSet())

            setOnPreferenceChangeListener { _, newValue ->
                preferences.edit().putStringSet(key, newValue as Set<String>).commit()
            }
        }
        val limitQualities = SwitchPreferenceCompat(screen.context).apply {
            key = "limit_qualities"
            title = "Anzahl der Videos auf 15 begrenzen"
            setDefaultValue(true)
            setOnPreferenceChangeListener { _, newValue ->
                preferences.edit().putBoolean(key, newValue as Boolean).commit()
            }
        }
        screen.addPreference(hosterPref)
        screen.addPreference(subSelection)
        screen.addPreference(limitQualities)
    }

    companion object {
        private val HOSTER_NAMES = arrayOf("Streamtape", "Voe", "StreamZ", "Vidoza", "Vidara", "StreamRuby")
        private val HOSTER_KEYS = arrayOf("stape", "voe", "streamz", "vidoza", "vidara", "streamruby")
        private val VOE_MIRRORS = listOf(
            "launchreliantcleaverriver",
            "fraudclatterflyingcar",
            "uptodatefinishconferenceroom",
            "realfinanceblogcenter",
        )
    }
}
