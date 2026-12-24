package eu.kanade.tachiyomi.animeextension.es.pelisplushd

import android.util.Base64
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.multisrc.pelisplus.Filters
import eu.kanade.tachiyomi.multisrc.pelisplus.PelisPlus
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.utils.bodyString
import keiyoushi.utils.catchingFlatMapBlocking
import keiyoushi.utils.flatMapCatching
import keiyoushi.utils.parseAs
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class Pelisplushd : PelisPlus() {

    override val name = "PelisPlusHD"

    override val baseUrl = "https://pelisplushd.bz"

    override val id: Long = 1400819034564144238L

    companion object {
        private val REGEX_VIDEO_OPTS = "'(https?://[^']*)'".toRegex()
        private val POW_CHALLENGE_REGEX = """POW_CHALLENGE\s*=\s*['"]([^'"]+)['"]""".toRegex()
        private val POW_DIFFICULTY_REGEX = """POW_DIFFICULTY\s*=\s*(\d+)""".toRegex()
        private val POW_SALT_REGEX = """POW_SALT\s*=\s*['"]([^'"]+)['"]""".toRegex()
        private const val POW_MAX_NONCE = 5_000_000

        // Many covers are linked in their original size of about 1 MB
        private val POSTER_SIZE_REGEX = "/t/p/(?:w154|original)/".toRegex()

        // "/serie/<slug>#s1-e2" or "/anime/<slug>#s1-e2", for episodes stored earlier "/serie/<slug>/temporada/1/capitulo/2"
        private val EPISODE_URL_REGEX = """(/(?:serie|anime)/[^/#?]+)(?:#s|/temporada/)(\d+)(?:-e|/capitulo/)(\d+)""".toRegex()
    }

    override fun popularAnimeSelector(): String = "div.Posters a.Posters-link"

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/series?page=$page")

    override fun popularAnimeFromElement(element: Element): SAnime = SAnime.create().apply {
        setUrlWithoutDomain(element.select("a").attr("abs:href"))
        title = element.select("a div.listing-content p").text()
        thumbnail_url = element.select("a img").attr("src").replace(POSTER_SIZE_REGEX, "/t/p/w200/")
    }

    override fun popularAnimeNextPageSelector(): String = "a.page-link[rel=next]"

    override fun episodeListParse(response: Response): List<SEpisode> {
        val episodes = mutableListOf<SEpisode>()
        val jsoup = response.asJsoup()
        if (response.request.url.toString().contains("/pelicula/")) {
            val episode = SEpisode.create().apply {
                episode_number = 1F
                name = "PELÍCULA"
                setUrlWithoutDomain(response.request.url.toString())
            }
            episodes.add(episode)
        } else {
            jsoup.select("div.tab-content div a").forEachIndexed { index, element ->
                val episode = SEpisode.create().apply {
                    episode_number = (index + 1).toFloat()
                    name = element.text()
                    setUrlWithoutDomain(element.attr("abs:href"))
                }
                episodes.add(episode)
            }
        }
        return episodes.reversed()
    }

    // Episodes are anchors on the series page, which loads their servers from this endpoint
    override fun videoListRequest(episode: SEpisode): Request {
        val match = EPISODE_URL_REGEX.find(episode.url) ?: return super.videoListRequest(episode)
        val (path, season, number) = match.destructured
        return GET("$baseUrl$path/episodio/$season/$number", headers)
    }

    override fun videoListParse(response: Response): List<Video> {
        val servers = if ("episodio" in response.request.url.pathSegments) {
            response.parseAs<EpisodeResponseDto>().data.servers.mapNotNull { it.url }
        } else {
            val data = response.asJsoup().selectFirst("script:containsData(video[1] = )")?.data().orEmpty()
            REGEX_VIDEO_OPTS.findAll(data).map { it.groupValues[1] }.toList()
        }
        if (servers.isEmpty()) throw Exception("No se encontraron servidores para este título")

        val videos = servers.filter { it.contains("embed69.org") }
            .flatMapCatching { opt ->
                val html = client.newCall(GET(opt, headers)).execute().bodyString()
                val docResponse = Jsoup.parse(html)
                val cryptoScript = docResponse.selectFirst("script:containsData(let dataLink)")?.data()
                if (!cryptoScript.isNullOrBlank()) {
                    val jsLinksMatch = cryptoScript.substringAfter("let dataLink =").substringBefore("];") + "]"
                    val powKey = solveProofOfWork(html)
                    jsLinksMatch.parseAs<List<DataLinkDto>>().flatMap { data ->
                        data.sortedEmbeds.filterNotNull()
                            .filter { it.type.equals("video", true) }
                            .mapNotNull { embed ->
                                val link = embed.link?.let { decryptLink(it, powKey) } ?: return@mapNotNull null
                                (embed.servername ?: "Embed69") to (data.videoLanguage ?: "") to link
                            }
                    }.catchingFlatMapBlocking {
                        serverVideoResolver(it.third, it.second, it.first)
                    }
                } else {
                    docResponse.select("li[onclick]")
                        .flatMap { fetchUrls(it.attr("onclick")) }
                        .catchingFlatMapBlocking { realUrl ->
                            serverVideoResolver(realUrl)
                        }
                }
            }

        return videos.ifEmpty {
            throw Exception("El reproductor de este título solo funciona en la web. Ábrelo en WebView")
        }
    }

    // embed69 derives the AES key from a small proof-of-work:
    // nonce = first n where sha256(challenge + n) starts with `difficulty` zeros,
    // key = sha256(challenge + nonce + salt).
    private fun solveProofOfWork(html: String): ByteArray? {
        val challenge = POW_CHALLENGE_REGEX.find(html)?.groupValues?.get(1) ?: return null
        val difficulty = POW_DIFFICULTY_REGEX.find(html)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val salt = POW_SALT_REGEX.find(html)?.groupValues?.get(1) ?: return null
        val prefix = "0".repeat(difficulty)
        val digest = MessageDigest.getInstance("SHA-256")
        var nonce = 0
        while (nonce < POW_MAX_NONCE) {
            val hash = digest.digest("$challenge$nonce".toByteArray()).joinToString("") { "%02x".format(it) }
            if (hash.startsWith(prefix)) {
                return digest.digest("$challenge$nonce$salt".toByteArray())
            }
            nonce++
        }
        return null
    }

    private fun decryptLink(link: String, key: ByteArray?): String? {
        if (link.startsWith("http", true)) return link
        if (key == null) return null
        return runCatching {
            val raw = Base64.decode(link, Base64.DEFAULT)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(raw.copyOfRange(0, 16)))
            String(cipher.doFinal(raw.copyOfRange(16, raw.size)), Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.startsWith("http") }
    }

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val filterList = if (filters.isEmpty()) getFilterList() else filters
        val genreFilter = filterList.find { it is GenreFilter } as GenreFilter
        val tagFilter = filterList.find { it is Tags } as Tags

        return when {
            query.isNotBlank() -> {
                val url = "$baseUrl/search".toHttpUrl().newBuilder()
                    .addQueryParameter("s", query)
                    .addQueryParameter("page", page.toString())
                    .build()
                GET(url, headers)
            }
            genreFilter.state != 0 -> GET("$baseUrl/${genreFilter.toUriPart()}?page=$page")
            tagFilter.state.isNotBlank() -> GET("$baseUrl/year/${tagFilter.state}?page=$page")
            else -> GET("$baseUrl/peliculas?page=$page")
        }
    }

    override fun animeDetailsParse(document: Document): SAnime = SAnime.create().apply {
        title = document.selectFirst("h1.fiche-title")!!.ownText()
        thumbnail_url = document.selectFirst(".fiche-poster img")?.absUrl("src")?.replace(POSTER_SIZE_REGEX, "/t/p/w500/")
        description = document.selectFirst(".fiche-synopsis")?.text()
        genre = document.select("a.item-meta-tag").joinToString { it.text() }
        status = if (document.location().contains("/pelicula/")) SAnime.COMPLETED else SAnime.UNKNOWN
    }

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        AnimeFilter.Header("La busqueda por texto ignora el filtro de año"),
        GenreFilter(),
        AnimeFilter.Header("Busqueda por año"),
        Tags("Año"),
    )

    private class GenreFilter :
        Filters.UriPartFilter(
            "Géneros",
            arrayOf(
                Pair("<selecionar>", ""),
                Pair("Peliculas", "peliculas"),
                Pair("Series", "series"),
                Pair("Doramas", "generos/dorama"),
                Pair("Animes", "animes"),
                Pair("Acción", "generos/accion"),
                Pair("Animación", "generos/animacion"),
                Pair("Aventura", "generos/aventura"),
                Pair("Ciencia Ficción", "generos/ciencia-ficcion"),
                Pair("Comedia", "generos/comedia"),
                Pair("Crimen", "generos/crimen"),
                Pair("Documental", "generos/documental"),
                Pair("Drama", "generos/drama"),
                Pair("Fantasía", "generos/fantasia"),
                Pair("Foreign", "generos/foreign"),
                Pair("Guerra", "generos/guerra"),
                Pair("Historia", "generos/historia"),
                Pair("Misterio", "generos/misterio"),
                Pair("Pelicula de Televisión", "generos/pelicula-de-la-television"),
                Pair("Romance", "generos/romance"),
                Pair("Suspense", "generos/suspense"),
                Pair("Terror", "generos/terror"),
                Pair("Western", "generos/western"),
            ),
        )

    private class Tags(name: String) : AnimeFilter.Text(name)

    infix fun <A, B> Pair<A, B>.to(c: String): Triple<A, B, String> = Triple(this.first, this.second, c)

    @Serializable
    data class DataLinkDto(
        @SerialName("video_language")
        val videoLanguage: String? = null,
        @SerialName("sortedEmbeds")
        val sortedEmbeds: List<SortedEmbedsDto?> = emptyList(),
    )

    @Serializable
    data class SortedEmbedsDto(
        val link: String? = null,
        val type: String? = null,
        val servername: String? = null,
    )

    @Serializable
    data class EpisodeResponseDto(val data: EpisodeDataDto)

    @Serializable
    data class EpisodeDataDto(val servers: List<EpisodeServerDto> = emptyList())

    @Serializable
    data class EpisodeServerDto(val url: String? = null)
}
