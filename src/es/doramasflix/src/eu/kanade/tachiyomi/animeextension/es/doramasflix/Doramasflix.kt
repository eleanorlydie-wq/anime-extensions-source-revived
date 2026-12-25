package eu.kanade.tachiyomi.animeextension.es.doramasflix

import android.util.Base64
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.burstcloudextractor.BurstCloudExtractor
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.fastreamextractor.FastreamExtractor
import aniyomi.lib.filemoonextractor.FilemoonExtractor
import aniyomi.lib.mixdropextractor.MixDropExtractor
import aniyomi.lib.mp4uploadextractor.Mp4uploadExtractor
import aniyomi.lib.okruextractor.OkruExtractor
import aniyomi.lib.streamlareextractor.StreamlareExtractor
import aniyomi.lib.streamtapeextractor.StreamTapeExtractor
import aniyomi.lib.streamwishextractor.StreamWishExtractor
import aniyomi.lib.upstreamextractor.UpstreamExtractor
import aniyomi.lib.uqloadextractor.UqloadExtractor
import aniyomi.lib.vidhideextractor.VidHideExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import aniyomi.lib.vudeoextractor.VudeoExtractor
import aniyomi.lib.youruploadextractor.YourUploadExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.awaitSuccess
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.parallelFlatMapBlocking
import keiyoushi.utils.parseAs
import keiyoushi.utils.parseGraphQLAs
import keiyoushi.utils.toJsonBody
import keiyoushi.utils.toJsonRequestBody
import keiyoushi.utils.tryParse
import keiyoushi.utils.useAsJsoup
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jsoup.nodes.Document
import uy.kohesive.injekt.injectLazy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class Doramasflix :
    AnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "Doramasflix"

    override val baseUrl = "https://doramasflix.in"

    private val apiUrl = "https://user-api.seriesapi.co/graphql"

    override val lang = "es"

    override val supportsLatest = true

    private val json: Json by injectLazy()

    companion object {
        private const val ACTION_MOVIE_LINKS = "getMovieLinks"
        private val ACTION_ID_REGEX = Regex("""createServerReference\)\("([0-9a-f]+)",[^)]*?"(\w+)"\)""")
        private val ID_REGEX = Regex("""\\?"movie\\?":\{\\?"_id\\?":\\?"([0-9a-f]{24})""")
        private val PAGE_LINK_REGEX = Regex("""\\"server\\":\\"([^"\\]*)\\",\\"lang\\":\\"([^"\\]*)\\",\\"link\\":\\"([^"\\]+)""")

        private const val PREF_LANGUAGE_KEY = "preferred_language"
        private const val PREF_LANGUAGE_DEFAULT = "[LAT]"
        private val LANGUAGE_LIST = arrayOf(
            "[ENG]", "[CAST]", "[LAT]", "[SUB]", "[POR]",
            "[COR]", "[JAP]", "[MAN]", "[TAI]", "[FIL]",
            "[IND]", "[VIET]",
        )

        private const val PREF_QUALITY_KEY = "preferred_quality"
        private const val PREF_QUALITY_DEFAULT = "1080"
        private val QUALITY_LIST = arrayOf("1080", "720", "480", "360")

        private const val PREF_SERVER_KEY = "preferred_server"
        private const val PREF_SERVER_DEFAULT = "Voe"
        private val SERVER_LIST = arrayOf(
            "YourUpload", "BurstCloud", "Voe", "Mp4Upload", "Doodstream",
            "Upload", "BurstCloud", "Upstream", "StreamTape", "Amazon",
            "Fastream", "Filemoon", "StreamWish", "Okru", "Streamlare",
            "Uqload",
        )

        // StreamWish tries its mirrors one after the other, and they can all lead to the same dead host
        private const val MIRRORS_TIMEOUT = 10_000L

        private const val PAGE_RELOADS = 3

        private const val PAGE_SIZE = 32
        private const val EPISODES_PAGE_SIZE = 100

        private const val ITEM_FIELDS = "_id slug name name_es poster_path poster __typename"

        private val DORAMAS_QUERY = $$"""
            query Doramas($page: Int, $limit: Int, $sort: SortDorama, $filter: FilterDoramasInput) {
              paginationDorama(page: $page, limit: $limit, sort: $sort, filter: $filter) {
                pageInfo { hasNextPage }
                items { $$ITEM_FIELDS }
              }
            }
        """.trimIndent()

        private val MOVIES_QUERY = $$"""
            query Movies($page: Int, $limit: Int, $sort: SortMovie, $filter: FilterMoviesInput) {
              paginationMovie(page: $page, limit: $limit, sort: $sort, filter: $filter) {
                pageInfo { hasNextPage }
                items { $$ITEM_FIELDS }
              }
            }
        """.trimIndent()

        private val SEARCH_QUERY = $$"""
            query Search($input: String!, $page: Int, $perPage: Int) {
              searchFullDoramas(input: $input, page: $page, perPage: $perPage) {
                pageInfo { hasNextPage }
                items { $$ITEM_FIELDS }
              }
              searchFullMovies(input: $input, page: $page, perPage: $perPage) {
                pageInfo { hasNextPage }
                items { $$ITEM_FIELDS }
              }
            }
        """.trimIndent()

        private val DORAMA_QUERY = $$"""
            query Dorama($slug: String!) {
              detailDorama(filter: { slug: $slug }) {
                _id name name_es overview poster_path poster isFinish
                genres { name } networks { name } cast { name }
                seasons { season_number emision }
              }
            }
        """.trimIndent()

        private val MOVIE_QUERY = $$"""
            query Movie($slug: String!) {
              detailMovie(filter: { slug: $slug }) {
                _id name name_es overview poster_path poster
                genres { name } networks { name } cast { name }
              }
            }
        """.trimIndent()

        private val EPISODES_QUERY = $$"""
            query Episodes($page: Int!, $limit: Int!, $serie_id: ID!, $season_number: Int!) {
              paginationEpisode(page: $page, limit: $limit, sort: NUMBER_ASC, filter: { serie_id: $serie_id, season_number: $season_number }) {
                pageInfo { hasNextPage }
                items { _id slug name episode_number season_number air_date }
              }
            }
        """.trimIndent()
    }

    private val preferences by getPreferencesLazy()

    private val apiHeaders by lazy {
        headers.newBuilder()
            .set("Origin", baseUrl)
            .set("Referer", "$baseUrl/")
            .build()
    }

    private fun apiRequest(query: String, variables: JsonObjectBuilder.() -> Unit): Request {
        val body = buildJsonObject {
            put("query", query)
            putJsonObject("variables", variables)
        }.toJsonRequestBody()
        return POST(apiUrl, apiHeaders, body)
    }

    private fun externalOrInternalImg(url: String, isThumb: Boolean = false): String = if (url.contains("https")) {
        url
    } else if (isThumb) {
        "https://image.tmdb.org/t/p/w220_and_h330_face$url"
    } else {
        "https://image.tmdb.org/t/p/w500$url"
    }

    // The API leaves out a missing poster at one time and sends an empty text at another
    private fun posterUrl(posterPath: String?, poster: String?, isThumb: Boolean = false): String? = listOf(posterPath, poster)
        .firstOrNull { !it.isNullOrEmpty() }
        ?.let { externalOrInternalImg(it, isThumb) }

    private fun displayTitle(name: String, nameEs: String?): String = if (nameEs.isNullOrBlank()) name else "$name ($nameEs)"

    override fun getAnimeUrl(anime: SAnime): String = baseUrl + anime.url

    override fun animeDetailsRequest(anime: SAnime): Request {
        val query = if (anime.url.contains("peliculas-online")) MOVIE_QUERY else DORAMA_QUERY
        return apiRequest(query) {
            put("slug", anime.url.substringBefore("?").substringAfterLast("/"))
        }
    }

    override fun animeDetailsParse(response: Response): SAnime {
        val data = response.parseGraphQLAs<DataDetails>()
        val details = data.detailMovie ?: data.detailDorama ?: throw Exception("No encontrado")
        return SAnime.create().apply {
            title = displayTitle(details.name, details.nameEs)
            description = details.overview?.trim()
            genre = details.genres?.mapNotNull { it.name }?.joinToString()
            author = details.networks?.firstOrNull()?.name
            artist = details.cast?.firstOrNull()?.name
            status = when {
                data.detailMovie != null || details.isFinish == true -> SAnime.COMPLETED
                details.seasons.orEmpty().any { it.emision == true } -> SAnime.ONGOING
                else -> SAnime.UNKNOWN
            }
            thumbnail_url = posterUrl(details.posterPath, details.poster)
        }
    }

    override fun episodeListRequest(anime: SAnime): Request = if (anime.url.contains("peliculas-online")) {
        GET(baseUrl + anime.url)
    } else {
        animeDetailsRequest(anime)
    }

    override fun episodeListParse(response: Response): List<SEpisode> {
        val url = response.request.url.toString()
        if (url.contains("peliculas-online")) {
            return listOf(
                SEpisode.create().apply {
                    episode_number = 1F
                    name = "Película"
                    setUrlWithoutDomain(url)
                },
            )
        }

        val dorama = response.parseGraphQLAs<DataDetails>().detailDorama ?: throw Exception("No encontrado")
        return dorama.seasons.orEmpty().map { it.seasonNumber }.distinct().sorted()
            .parallelFlatMapBlocking { season -> parseEpisodeListJson(fetchEpisodes(dorama.id, season)) }
            .reversed()
    }

    private suspend fun fetchEpisodes(serieId: String, season: Long): List<ListEpisode> {
        val episodes = mutableListOf<ListEpisode>()
        var page = 1
        do {
            val request = apiRequest(EPISODES_QUERY) {
                put("page", page)
                put("limit", EPISODES_PAGE_SIZE)
                put("serie_id", serieId)
                put("season_number", season)
            }
            val result = client.newCall(request).awaitSuccess().parseGraphQLAs<DataEpisode>().paginationEpisode
            episodes += result.items
            page++
        } while (result.pageInfo.hasNextPage && result.items.isNotEmpty())
        return episodes
    }

    private fun parseEpisodeListJson(episodes: List<ListEpisode>): List<SEpisode> {
        var isUpcoming = false
        val currentDate = Date().time
        val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ENGLISH).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return episodes.mapIndexed { idx, episodeObject ->
            // The API answers with milliseconds at one time and with a written date at another
            val dateEp = episodeObject.airDate?.let { it.toLongOrNull() ?: dateFormat.tryParse(it) }?.takeIf { it > 0L }
            val nameEp = if (episodeObject.name.isNullOrEmpty()) "- Capítulo ${episodeObject.episodeNumber}" else "- ${episodeObject.name}"
            if (dateEp != null && dateEp > currentDate && !isUpcoming) isUpcoming = true

            SEpisode.create().apply {
                name = "T${episodeObject.seasonNumber} - E${episodeObject.episodeNumber} $nameEp"
                episode_number = episodeObject.episodeNumber?.toFloat() ?: idx.toFloat()
                date_upload = dateEp ?: 0L
                scanlator = if (isUpcoming) "Próximamente..." else null
                setUrlWithoutDomain(urlSolverByType("episode", episodeObject.slug) + "?id=${episodeObject.id}")
            }
        }
    }

    override fun latestUpdatesParse(response: Response): AnimesPage = popularAnimeParse(response)

    override fun latestUpdatesRequest(page: Int): Request = doramasRequest(page, "CREATEDAT_DESC")

    override fun popularAnimeRequest(page: Int): Request = doramasRequest(page, "POPULARITY_DESC")

    private fun doramasRequest(page: Int, sort: String, isTVShow: Boolean = false): Request = apiRequest(DORAMAS_QUERY) {
        put("page", page)
        put("limit", PAGE_SIZE)
        put("sort", sort)
        putJsonObject("filter") { put("isTVShow", isTVShow) }
    }

    override fun popularAnimeParse(response: Response): AnimesPage {
        val data = response.parseGraphQLAs<DataPagination>()
        val pages = listOfNotNull(data.paginationDorama, data.paginationMovie, data.searchFullDoramas, data.searchFullMovies)
        val animeList = pages.flatMap { it.items }.map { animeObject ->
            SAnime.create().apply {
                title = displayTitle(animeObject.name, animeObject.nameEs)
                thumbnail_url = posterUrl(animeObject.posterPath, animeObject.poster, isThumb = true)
                setUrlWithoutDomain(urlSolverByType(animeObject.typename, animeObject.slug, animeObject.id))
            }
        }
        return AnimesPage(animeList, pages.any { it.pageInfo.hasNextPage })
    }

    private val languages = arrayOf(
        Pair("36", "[ENG]"),
        Pair("37", "[CAST]"),
        Pair("38", "[LAT]"),
        Pair("192", "[SUB]"),
        Pair("1327", "[POR]"),
        Pair("13109", "[COR]"),
        Pair("13110", "[JAP]"),
        Pair("13111", "[MAN]"),
        Pair("13112", "[TAI]"),
        Pair("13113", "[FIL]"),
        Pair("13114", "[IND]"),
        Pair("343422", "[VIET]"),
    )

    private fun String.getLang(): String = languages.firstOrNull { it.first == this }?.second ?: ""

    private fun urlSolverByType(type: String, slug: String, id: String? = ""): String = when (type.lowercase()) {
        "dorama" -> "$baseUrl/doramas-online/$slug?id=$id"
        "episode" -> "$baseUrl/episodios/$slug"
        "movie" -> "$baseUrl/peliculas-online/$slug?id=$id"
        else -> ""
    }

    override fun searchAnimeParse(response: Response): AnimesPage = popularAnimeParse(response)

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val filterList = if (filters.isEmpty()) getFilterList() else filters
        val genreFilter = filterList.find { it is GenreFilter } as GenreFilter

        return when {
            query.isNotBlank() -> searchQueryRequest(page, query)
            "peliculas" in genreFilter.toUriPart() -> popularMovieRequest(page)
            "variedades" in genreFilter.toUriPart() -> doramasRequest(page, "CREATEDAT_DESC", isTVShow = true)
            else -> popularAnimeRequest(page)
        }
    }

    private fun searchQueryRequest(page: Int, query: String): Request = apiRequest(SEARCH_QUERY) {
        put("input", query.replace("+", " "))
        put("page", page)
        put("perPage", PAGE_SIZE)
    }

    private fun popularMovieRequest(page: Int): Request = apiRequest(MOVIES_QUERY) {
        put("page", page)
        put("limit", PAGE_SIZE)
        put("sort", "CREATEDAT_DESC")
        putJsonObject("filter") {}
    }

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        AnimeFilter.Header("La busqueda por texto ignora el filtro"),
        GenreFilter(),
    )

    private class GenreFilter :
        UriPartFilter(
            "Géneros",
            arrayOf(
                Pair("Doramas", "doramas"),
                Pair("Películas", "peliculas"),
                Pair("Variedades", "variedades"),
            ),
        )

    private open class UriPartFilter(displayName: String, val vals: Array<Pair<String, String>>) : AnimeFilter.Select<String>(displayName, vals.map { it.first }.toTypedArray()) {
        fun toUriPart() = vals[state].second
    }

    // The site is a Next.js app: movie links are served by a server action, keyed by an id that
    // changes between deployments, so it's rediscovered from the JS chunks when it goes stale.
    private val actionIds = mutableMapOf(
        ACTION_MOVIE_LINKS to "4001add532f83d7cda1cff9c6e163b7f1fe6fc48e1",
    )

    private fun discoverActionIds(document: Document) {
        val chunks = document.select("script[src*=/_next/static/chunks/]").map { it.absUrl("src") }
        chunks.parallelCatchingFlatMapBlocking { chunkUrl ->
            val body = client.newCall(GET(chunkUrl, headers)).awaitSuccess().body.string()
            ACTION_ID_REGEX.findAll(body).forEach { match ->
                val (id, name) = match.destructured
                if (name == ACTION_MOVIE_LINKS) actionIds[name] = id
            }
            emptyList<Unit>()
        }
    }

    private fun fetchLinks(pageUrl: String, action: String, body: String, document: Document): List<RscLink> {
        repeat(2) { attempt ->
            val actionHeaders = headers.newBuilder()
                .set("Accept", "text/x-component")
                .set("Next-Action", actionIds.getValue(action))
                .set("Referer", pageUrl)
                .build()
            val result = client.newCall(POST(pageUrl, actionHeaders, body.toRequestBody("text/plain;charset=UTF-8".toMediaType()))).execute()
            val text = result.use { it.body.string() }
            val line = text.lineSequence().firstOrNull { it.startsWith("1:[") }
            if (line != null) return runCatching { json.decodeFromString<List<RscLink>>(line.substring(2)) }.getOrDefault(emptyList())
            if (attempt == 0) discoverActionIds(document)
        }
        throw Exception("El sitio no entregó los servidores de esta película")
    }

    // links look like https://embedshortener.co/e/<jwt> where the jwt payload holds base64(url)
    private fun resolveEmbedLink(link: String): String {
        if ("embedshortener" !in link) return link
        return runCatching {
            val payload = link.substringAfterLast("/").split(".")[1]
            val claim = String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))
            val encoded = json.decodeFromString<JsonObject>(claim)["link"]!!.jsonPrimitive.content
            String(Base64.decode(encoded, Base64.DEFAULT))
        }.getOrDefault(link)
    }

    override fun videoListParse(response: Response): List<Video> {
        val pageUrl = response.request.url
        val tried = mutableSetOf<String>()

        fun List<RscLink>.toVideos() = mapNotNull { l ->
            val link = l.link?.let(::resolveEmbedLink) ?: return@mapNotNull null
            link to (l.lang?.getLang() ?: "")
        }.filter { tried.add(it.first) }.parallelCatchingFlatMapBlocking { (link, lang) ->
            serverVideoResolver(getRealLink(link), lang)
        }

        val links = getLinks(pageUrl, response.body.string())
        if (links.isEmpty()) throw Exception("El sitio todavía no ofrece servidores para este título")

        return links.toVideos().ifEmpty {
            // Every load offers another random pick of the servers, so a pick without a usable one is not the end
            List(PAGE_RELOADS) {
                client.newCall(response.request).execute().use { getLinks(pageUrl, it.body.string()) }
            }.flatten().toVideos()
        }.ifEmpty { throw Exception("Ningún servidor compatible respondió para este título") }
    }

    private fun getLinks(url: HttpUrl, html: String): List<RscLink> {
        val pageUrl = url.toString()
        if ("/peliculas-online/" in pageUrl) {
            val movieId = url.queryParameter("id") ?: ID_REGEX.find(html)?.groupValues?.get(1)
                ?: throw Exception("No encontrado")
            return fetchLinks(pageUrl, ACTION_MOVIE_LINKS, "[{\"movie_id\":\"$movieId\"}]", org.jsoup.Jsoup.parse(html, pageUrl))
        }

        // Episode pages carry their links in the page data
        return PAGE_LINK_REGEX.findAll(html).map { match ->
            val (server, lang, link) = match.destructured
            RscLink(server, lang, link)
        }.toList()
    }

    private suspend fun getRealLink(link: String): String {
        if (!link.contains("fkplayer.xyz")) return link

        val token = client.newCall(GET(link)).awaitSuccess().useAsJsoup()
            .selectFirst("script:containsData({\"props\":{\"pageProps\":{)")?.data()
            ?.parseAs<TokenModel>()

        val requestBody = "{\"token\":\"${token?.props?.pageProps?.token ?: token?.query?.token}\"}".toJsonBody()

        val headersVideo = headers.newBuilder()
            .add("origin", "https://${link.toHttpUrl().host}")
            .add("Content-Type", "application/json")
            .build()

        val json = client.newCall(POST("https://fkplayer.xyz/api/decoding", headersVideo, requestBody))
            .awaitSuccess().parseAs<VideoToken>()

        return String(Base64.decode(json.link, Base64.DEFAULT))
    }

    // The list is only shown once every server has answered, so a dead host must not hold it up.
    private val serverClient by lazy {
        client.newBuilder().connectTimeout(5, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
    }

    private suspend fun serverVideoResolver(url: String, prefix: String = ""): List<Video> {
        val embedUrl = url.lowercase()
        return when {
            "voe" in embedUrl -> VoeExtractor(serverClient, headers).videosFromUrl(url, " $prefix")

            "ok.ru" in embedUrl || "okru" in embedUrl -> OkruExtractor(serverClient).videosFromUrl(url, prefix = "$prefix ")

            "filemoon" in embedUrl || "moonplayer" in embedUrl -> {
                val vidHeaders = headers.newBuilder()
                    .add("Origin", "https://${url.toHttpUrl().host}")
                    .add("Referer", "https://${url.toHttpUrl().host}/")
                    .build()
                FilemoonExtractor(serverClient).videosFromUrl(url, prefix = "$prefix Filemoon:", headers = vidHeaders)
            }

            "uqload" in embedUrl -> UqloadExtractor(serverClient).videosFromUrl(url, prefix = prefix)

            "mp4upload" in embedUrl -> Mp4uploadExtractor(serverClient).videosFromUrl(url, prefix = "$prefix ", headers = headers)

            "doodstream" in embedUrl || "dood." in embedUrl ->
                listOf(DoodExtractor(serverClient).videoFromUrl(url.replace("https://doodstream.com/e/", "https://dood.to/e/"), "$prefix DoodStream")!!)

            "streamlare" in embedUrl -> StreamlareExtractor(serverClient).videosFromUrl(url, prefix = prefix)

            "mixdrop" in embedUrl || "mxdrop" in embedUrl || "m1xdrop" in embedUrl -> MixDropExtractor(serverClient).videosFromUrl(url, prefix = "$prefix ")

            "yourupload" in embedUrl || "upload" in embedUrl -> YourUploadExtractor(serverClient).videoFromUrl(url, headers = headers, prefix = "$prefix ")

            "wishembed" in embedUrl || "streamwish" in embedUrl || "strwish" in embedUrl || "wish" in embedUrl || "ghbrisk" in embedUrl -> {
                val docHeaders = headers.newBuilder()
                    .add("Origin", "https://streamwish.to")
                    .add("Referer", "https://streamwish.to/")
                    .build()
                withTimeoutOrNull(MIRRORS_TIMEOUT) {
                    StreamWishExtractor(serverClient, docHeaders).videosFromUrl(url, videoNameGen = { "$prefix StreamWish:$it" })
                }.orEmpty()
            }

            "burstcloud" in embedUrl || "burst" in embedUrl -> BurstCloudExtractor(serverClient).videoFromUrl(url, headers = headers, prefix = "$prefix ")

            "fastream" in embedUrl -> FastreamExtractor(serverClient, headers).videosFromUrl(url, prefix = "$prefix Fastream:")

            "upstream" in embedUrl -> UpstreamExtractor(serverClient).videosFromUrl(url, prefix = "$prefix ")

            "streamtape" in embedUrl || "stp" in embedUrl || "stape" in embedUrl -> listOf(StreamTapeExtractor(serverClient).videoFromUrl(url, quality = "$prefix StreamTape")!!)

            "ahvsh" in embedUrl || "streamhide" in embedUrl || "vidhide" in embedUrl || "callistanise" in embedUrl -> VidHideExtractor(serverClient, headers).videosFromUrl(url, videoNameGen = { "$prefix StreamHide:$it" })

            "filelions" in embedUrl || "lion" in embedUrl -> withTimeoutOrNull(MIRRORS_TIMEOUT) {
                StreamWishExtractor(serverClient, headers).videosFromUrl(url, videoNameGen = { "$prefix FileLions:$it" })
            }.orEmpty()

            "vudeo" in embedUrl || "vudea" in embedUrl -> VudeoExtractor(serverClient).videosFromUrl(url, "$prefix ")

            else -> emptyList()
        }
    }

    override fun List<Video>.sort(): List<Video> {
        val quality = preferences.getString(PREF_QUALITY_KEY, PREF_QUALITY_DEFAULT)!!
        val server = preferences.getString(PREF_SERVER_KEY, PREF_SERVER_DEFAULT)!!
        val lang = preferences.getString(PREF_LANGUAGE_KEY, PREF_LANGUAGE_DEFAULT)!!
        return this.sortedWith(
            compareBy(
                { it.quality.contains(lang) },
                { it.quality.contains(server, true) },
                { it.quality.contains(quality) },
                { Regex("""(\d+)p""").find(it.quality)?.groupValues?.get(1)?.toIntOrNull() ?: 0 },
            ),
        ).reversed()
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_LANGUAGE_KEY
            title = "Preferred language"
            entries = LANGUAGE_LIST
            entryValues = LANGUAGE_LIST
            setDefaultValue(PREF_LANGUAGE_DEFAULT)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }.also(screen::addPreference)

        ListPreference(screen.context).apply {
            key = PREF_QUALITY_KEY
            title = "Preferred quality"
            entries = QUALITY_LIST
            entryValues = QUALITY_LIST
            setDefaultValue(PREF_QUALITY_DEFAULT)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }.also(screen::addPreference)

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
}
