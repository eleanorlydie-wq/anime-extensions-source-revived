package eu.kanade.tachiyomi.animeextension.es.latanime

import android.util.Base64
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.filemoonextractor.FilemoonExtractor
import aniyomi.lib.mixdropextractor.MixDropExtractor
import aniyomi.lib.mp4uploadextractor.Mp4uploadExtractor
import aniyomi.lib.okruextractor.OkruExtractor
import aniyomi.lib.streamwishextractor.StreamWishExtractor
import aniyomi.lib.universalextractor.UniversalExtractor
import aniyomi.lib.uqloadextractor.UqloadExtractor
import aniyomi.lib.vidguardextractor.VidGuardExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import aniyomi.lib.youruploadextractor.YourUploadExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class Latanime :
    ParsedAnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "Latanime"

    override val baseUrl = "https://latanime.org"

    override val lang = "es"

    override val supportsLatest = true

    private val preferences by getPreferencesLazy()

    // ============================== Popular ===============================

    override fun popularAnimeSelector(): String = "div.row > div:has(a[href*=/anime/])"

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/emision?p=$page")

    override fun popularAnimeFromElement(element: Element): SAnime {
        val anime = SAnime.create()

        anime.setUrlWithoutDomain(element.selectFirst("a[href*=/anime/]")!!.attr("href").toHttpUrl().encodedPath)
        anime.title = element.selectFirst("div.seriedetails > h2, div.seriedetails > h3")!!.text()
        anime.thumbnail_url = element.imageUrl()

        return anime
    }

    override fun popularAnimeNextPageSelector(): String = "ul.pagination > li.active ~ li:has(a)"

    // =============================== Latest ===============================

    override fun latestUpdatesRequest(page: Int): Request = GET(baseUrl)

    // The home page lists the newest episodes: /ver/<anime>-episodio-<number>
    override fun latestUpdatesSelector(): String = "article > a[href*=/ver/]"

    override fun latestUpdatesParse(response: Response): AnimesPage {
        val animes = response.asJsoup().select(latestUpdatesSelector()).map(::latestUpdatesFromElement)
        return AnimesPage(animes.distinctBy { it.url }, false)
    }

    override fun latestUpdatesFromElement(element: Element): SAnime = SAnime.create().apply {
        val slug = element.attr("href").substringAfter("/ver/").replace(EPISODE_SUFFIX_REGEX, "")
        setUrlWithoutDomain("/anime/$slug")
        title = element.selectFirst("div.info > h3")!!.text().replace(EPISODE_PREFIX_REGEX, "")
        thumbnail_url = element.imageUrl()
    }

    override fun latestUpdatesNextPageSelector(): String? = null

    // =============================== Search ===============================

    override fun searchAnimeSelector(): String = popularAnimeSelector()

    override fun searchAnimeFromElement(element: Element): SAnime = popularAnimeFromElement(element)

    override fun searchAnimeNextPageSelector(): String = popularAnimeNextPageSelector()

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val filterList = if (filters.isEmpty()) getFilterList() else filters

        val yearFilter = filterList.find { it is YearFilter } as YearFilter
        val genreFilter = filterList.find { it is GenreFilter } as GenreFilter
        val letterFilter = filterList.find { it is LetterFilter } as LetterFilter
        val categoryFilter = filterList.find { it is CategoryFilter } as CategoryFilter

        val url = baseUrl.toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) {
                addPathSegment("buscar")
                addQueryParameter("q", query)
            } else {
                addPathSegment("animes")
                addQueryParameter("fecha", yearFilter.toUriPart())
                addQueryParameter("genero", genreFilter.toUriPart())
                addQueryParameter("letra", letterFilter.toUriPart())
                addQueryParameter("categoria", categoryFilter.toUriPart())
            }
            addQueryParameter("p", page.toString())
        }.build()
        return GET(url)
    }

    // ============================== Filters ===============================

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        AnimeFilter.Header("La busqueda por texto ignora el filtro"),
        YearFilter(),
        GenreFilter(),
        LetterFilter(),
        CategoryFilter(),
    )

    private class YearFilter :
        UriPartFilter(
            "Año",
            arrayOf(
                Pair("Seleccionar", "false"),
                Pair("2026", "2026"),
                Pair("2025", "2025"),
                Pair("2024", "2024"),
                Pair("2023", "2023"),
                Pair("2022", "2022"),
                Pair("2021", "2021"),
                Pair("2020", "2020"),
                Pair("2019", "2019"),
                Pair("2018", "2018"),
                Pair("2017", "2017"),
                Pair("2016", "2016"),
                Pair("2015", "2015"),
                Pair("2014", "2014"),
                Pair("2013", "2013"),
                Pair("2012", "2012"),
                Pair("2011", "2011"),
                Pair("2010", "2010"),
                Pair("2009", "2009"),
                Pair("2008", "2008"),
                Pair("2007", "2007"),
                Pair("2006", "2006"),
                Pair("2005", "2005"),
                Pair("2004", "2004"),
                Pair("2003", "2003"),
                Pair("2002", "2002"),
                Pair("2001", "2001"),
                Pair("2000", "2000"),
                Pair("1999", "1999"),
                Pair("1998", "1998"),
                Pair("1997", "1997"),
                Pair("1996", "1996"),
                Pair("1995", "1995"),
                Pair("1994", "1994"),
                Pair("1993", "1993"),
                Pair("1992", "1992"),
                Pair("1991", "1991"),
                Pair("1990", "1990"),
                Pair("1989", "1989"),
                Pair("1988", "1988"),
                Pair("1987", "1987"),
                Pair("1986", "1986"),
                Pair("1985", "1985"),
                Pair("1984", "1984"),
                Pair("1983", "1983"),
                Pair("1982", "1982"),
            ),
        )

    private class GenreFilter :
        UriPartFilter(
            "Genéros",
            arrayOf(
                Pair("Seleccionar", "false"),
                Pair("Acción", "accion"),
                Pair("Aventura", "aventura"),
                Pair("Carreras", "carreras"),
                Pair("Ciencia Ficción", "ciencia-ficcion"),
                Pair("Comedia", "comedia"),
                Pair("Cyberpunk", "cyberpunk"),
                Pair("Deportes", "deportes"),
                Pair("Drama", "drama"),
                Pair("Ecchi", "ecchi"),
                Pair("Escolares", "escolares"),
                Pair("Fantasía", "fantasia"),
                Pair("Gore", "gore"),
                Pair("Harem", "harem"),
                Pair("Horror", "horror"),
                Pair("Josei", "josei"),
                Pair("Lucha", "lucha"),
                Pair("Magia", "magia"),
                Pair("Mecha", "mecha"),
                Pair("Militar", "militar"),
                Pair("Misterio", "misterio"),
                Pair("Música", "musica"),
                Pair("Parodias", "parodias"),
                Pair("Psicológico", "psicologico"),
                Pair("Recuerdos de la vida", "recuerdos-de-la-vida"),
                Pair("Seinen", "seinen"),
                Pair("Shojo", "shojo"),
                Pair("Shonen", "shonen"),
                Pair("Sobrenatural", "sobrenatural"),
                Pair("Vampiros", "vampiros"),
                Pair("Yaoi", "yaoi"),
                Pair("Yuri", "yuri"),
                Pair("Latino", "latino"),
                Pair("Espacial", "espacial"),
                Pair("Histórico", "historico"),
                Pair("Samurai", "samurai"),
                Pair("Artes Marciales", "artes-marciales"),
                Pair("Demonios", "demonios"),
                Pair("Romance", "romance"),
                Pair("Dementia", "dementia"),
                Pair("Policía", "policia"),
                Pair("Castellano", "castellano"),
                Pair("Historia paralela", "historia-paralela"),
                Pair("Aenime", "aenime"),
                Pair("Donghua", "donghua"),
                Pair("Blu-ray", "blu-ray"),
                Pair("Monogatari", "monogatari"),
                Pair("Suspenso", "suspenso"),
                Pair("Isekai", "isekai"),
            ),
        )

    private class LetterFilter :
        UriPartFilter(
            "Letra",
            arrayOf(
                Pair("Seleccionar", "false"),
                Pair("0-9", "09"),
                Pair("A", "A"),
                Pair("B", "B"),
                Pair("C", "C"),
                Pair("D", "D"),
                Pair("E", "E"),
                Pair("F", "F"),
                Pair("G", "G"),
                Pair("H", "H"),
                Pair("I", "I"),
                Pair("J", "J"),
                Pair("K", "K"),
                Pair("L", "L"),
                Pair("M", "M"),
                Pair("N", "N"),
                Pair("O", "O"),
                Pair("P", "P"),
                Pair("Q", "Q"),
                Pair("R", "R"),
                Pair("S", "S"),
                Pair("T", "T"),
                Pair("U", "U"),
                Pair("V", "V"),
                Pair("W", "W"),
                Pair("X", "X"),
                Pair("Y", "Y"),
                Pair("Z", "Z"),
            ),
        )

    private class CategoryFilter :
        UriPartFilter(
            "Categoría",
            arrayOf(
                Pair("Seleccionar", "false"),
                Pair("Anime", "anime"),
                Pair("Ova", "ova"),
                Pair("Película", "Película"),
                Pair("Especial", "especial"),
                Pair("Corto", "corto"),
                Pair("Ona", "ona"),
                Pair("Donghua", "donghua"),
                Pair("Sin Censura", "sin-censura"),
                Pair("Preestreno", "preestreno"),
                Pair("Película 1080p", "pelicula-1080p"),
                Pair("Latino", "latino"),
                Pair("Película Latino", "Película Latino"),
                Pair("Castellano", "castellano"),
                Pair("Película Castellano", "Película Castellano"),
                Pair("Ova Latino", "ova-latino"),
                Pair("Ova Castellano", "ova-castellano"),
                Pair("Latino Sin Censura", "latino-sin-censura"),
                Pair("Live Action", "live-action"),
                Pair("Cartoon", "Cartoon"),
                Pair("Catalán", "catalan"),
            ),
        )

    private open class UriPartFilter(displayName: String, val vals: Array<Pair<String, String>>) : AnimeFilter.Select<String>(displayName, vals.map { it.first }.toTypedArray()) {
        fun toUriPart() = vals[state].second
    }

    // =========================== Anime Details ============================

    override fun animeDetailsParse(document: Document): SAnime {
        val anime = SAnime.create()
        anime.title = document.selectFirst("h1")!!.text()
        anime.genre = document.select("a[href*=/genero/]").eachText().joinToString()
        anime.description = listOfNotNull(
            document.selectFirst("p.my-2")?.text(),
            document.selectFirst("p.fs-6")?.text(),
        ).joinToString("\n\n")
        // The state is a class name: "btn-estado estreno" or "btn-estado finalizado"
        val state = document.selectFirst("button.btn-estado:not(#follow_d)")
        anime.status = when {
            state == null -> SAnime.UNKNOWN
            state.hasClass("finalizado") -> SAnime.COMPLETED
            state.hasClass("estreno") -> SAnime.ONGOING
            else -> SAnime.UNKNOWN
        }
        document.selectFirst("img.img-fluid2")?.imageUrl()?.let { anime.thumbnail_url = it }
        return anime
    }

    // ============================== Episodes ==============================

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()
        return document.select(episodeListSelector()).map { episodeFromElement(it) }.reversed()
    }

    override fun episodeListSelector() = "a[href*=/ver/]:has(div.cap-layout)"

    override fun episodeFromElement(element: Element): SEpisode {
        val episode = SEpisode.create()
        val title = element.text()
        val number = EPISODE_SUFFIX_REGEX.find(element.attr("href"))?.groupValues?.get(1)
        episode.episode_number = number?.toFloatOrNull() ?: 0F
        episode.name = title.replace("- ", "")
        episode.setUrlWithoutDomain(element.attr("href").toHttpUrl().encodedPath)
        return episode
    }

    /*--------------------------------Video extractors------------------------------------*/
    private val okruExtractor by lazy { OkruExtractor(client) }
    private val mp4uploadExtractor by lazy { Mp4uploadExtractor(client) }
    private val voeExtractor by lazy { VoeExtractor(client, headers) }
    private val uqloadExtractor by lazy { UqloadExtractor(client) }
    private val doodExtractor by lazy { DoodExtractor(client) }
    private val yourUploadExtractor by lazy { YourUploadExtractor(client) }
    private val filemoonExtractor by lazy { FilemoonExtractor(client) }
    private val streamWishExtractor by lazy { StreamWishExtractor(client, headers) }
    private val vidGuardExtractor by lazy { VidGuardExtractor(client) }
    private val mixDropExtractor by lazy { MixDropExtractor(client) }
    private val universalExtractor by lazy { UniversalExtractor(client) }

    // ============================ Video Links =============================

    override fun videoListParse(response: Response): List<Video> {
        val document = response.asJsoup()
        return document.select(videoListSelector())
            .mapNotNull { videoElement ->
                val serverTitle = videoElement.ownText()
                val url = runCatching {
                    String(Base64.decode(videoElement.attr("data-player"), Base64.DEFAULT))
                }.getOrNull() ?: return@mapNotNull null
                // Mega needs its own decryption, and Byse only plays on its own page
                if ("mega.nz" in url || "byse" in url) return@mapNotNull null
                val matched = conventions.firstOrNull { (_, names) -> names.any { it.lowercase() in url.lowercase() || it.lowercase() in serverTitle.lowercase() } }?.first
                Triple(matched, serverTitle, url)
            }
            // Hosts without an extractor go last
            .sortedBy { it.first == null }
            .parallelCatchingFlatMapBlocking { (matched, serverTitle, url) ->
                val prefix = "$serverTitle - "
                when (matched) {
                    "voe" -> voeExtractor.videosFromUrl(url, prefix)
                    "okru" -> okruExtractor.videosFromUrl(url, prefix)
                    "filemoon" -> filemoonExtractor.videosFromUrl(url, prefix = "${prefix}Filemoon:")
                    "mp4upload" -> mp4uploadExtractor.videosFromUrl(url, headers, prefix = prefix)
                    "uqload" -> uqloadExtractor.videosFromUrl(url, prefix)
                    "doodstream" -> doodExtractor.videosFromUrl(url, "${prefix}DoodStream")
                    "yourupload" -> yourUploadExtractor.videoFromUrl(url, headers = headers, prefix = prefix)
                    "streamwish" -> streamWishExtractor.videosFromUrl(url, videoNameGen = { "${prefix}StreamWish:$it" })
                    "vidguard" -> vidGuardExtractor.videosFromUrl(url, prefix = prefix)
                    "mixdrop" -> mixDropExtractor.videosFromUrl(url, prefix = prefix)
                    else -> universalExtractor.videosFromUrl(url, headers, prefix = serverTitle)
                }
            }
            .ifEmpty { throw Exception("Ningún servidor compatible respondió para este episodio") }
    }

    private val conventions = listOf(
        "voe" to listOf("voe", "tubelessceliolymph", "simpulumlamerop", "urochsunloath", "nathanfromsubject", "yip.", "metagnathtuggers", "donaldlineelse"),
        "okru" to listOf("ok.ru", "okru"),
        "filemoon" to listOf("filemoon", "moonplayer", "moviesm4u", "files.im"),
        "mp4upload" to listOf("mp4upload", "mp4"),
        "uqload" to listOf("uqload"),
        "doodstream" to listOf("doodstream", "dood.", "ds2play", "doods.", "ds2video", "dooood", "d000d", "d0000d", "dsvplay", "playmogo", "myvidplay", "vidply", "doply"),
        "yourupload" to listOf("yourupload", "upload"),
        "streamwish" to listOf("wishembed", "streamwish", "strwish", "wish", "Kswplayer", "Swhoi", "Multimovies", "Uqloads", "neko-stream", "swdyu", "iplayerhls", "streamgg"),
        "vidguard" to listOf("vembed", "guard", "listeamed", "bembed", "vgfplay"),
        "mixdrop" to listOf("mixdrop", "mxdrop"),
    )

    override fun videoListSelector() = "li#play-video > a.play-video"

    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()

    override fun videoUrlParse(document: Document) = throw UnsupportedOperationException()

    // ============================= Utilities ==============================

    // Below the first images "src" is a placeholder, the real address is in "data-src"
    private fun Element.imageUrl(): String? = selectFirst("img")
        ?.let { it.attr("abs:data-src").ifEmpty { it.attr("abs:src") } }

    override fun List<Video>.sort(): List<Video> {
        val quality = preferences.getString("preferred_quality", "1080")!!

        return this.sortedWith(
            compareBy { it.quality.contains(quality) },
        ).reversed()
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val videoQualityPref = ListPreference(screen.context).apply {
            key = "preferred_quality"
            title = "Preferred quality"
            entries = arrayOf("1080p", "720p", "480p", "360p", "240p")
            entryValues = arrayOf("1080", "720", "480", "360", "240")
            setDefaultValue("1080")
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }
        screen.addPreference(videoQualityPref)
    }

    companion object {
        private val EPISODE_SUFFIX_REGEX = Regex("""-episodio-(\d+(?:\.\d+)?)$""")
        private val EPISODE_PREFIX_REGEX = Regex("""^Episodio\s+[\d.]+\s*-\s*""")
    }
}
