package eu.kanade.tachiyomi.animeextension.de.filmpalast

import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.vidaraextractor.VidaraExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import eu.kanade.tachiyomi.animeextension.de.filmpalast.extractors.FirestreamExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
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

class FilmPalast :
    ParsedAnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "FilmPalast"

    override val baseUrl = "https://filmpalast.to"

    override val lang = "de"

    override val supportsLatest = true

    private val preferences by getPreferencesLazy()

    override fun popularAnimeSelector(): String = "article.liste > a"

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/movies/top/page/$page")

    override fun popularAnimeFromElement(element: Element): SAnime {
        val anime = SAnime.create()
        anime.setUrlWithoutDomain(element.attr("href"))
        val file = element.select("img").attr("src")
        anime.thumbnail_url = "$baseUrl$file"
        anime.title = element.attr("title")
        return anime
    }

    override fun popularAnimeNextPageSelector(): String = "a.pageing:contains(vorwärts)"

    // episodes

    override fun episodeListSelector() = throw UnsupportedOperationException()

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()

        // The page of a series episode lists every episode of every season.
        val seriesEpisodes = document.select(SERIES_EPISODE_SELECTOR).distinctBy { it.attr("href") }
        if (seriesEpisodes.isNotEmpty()) {
            return seriesEpisodes.mapIndexed { index, element ->
                SEpisode.create().apply {
                    setUrlWithoutDomain(element.attr("abs:href"))
                    val text = element.ownText()
                    name = EPISODE_REGEX.find(text)?.destructured
                        ?.let { (season, episode) -> "Staffel ${season.toInt()} Folge ${episode.toInt()}" }
                        ?: text
                    episode_number = (index + 1).toFloat()
                }
            }.reversed()
        }

        return listOf(
            SEpisode.create().apply {
                name = "Film"
                episode_number = 1F
                setUrlWithoutDomain(document.select("link[rel=canonical]").attr("href"))
            },
        )
    }

    override fun episodeFromElement(element: Element): SEpisode = throw UnsupportedOperationException()

    // Video Extractor

    override fun videoListParse(response: Response): List<Video> {
        val document = response.asJsoup()
        return videosFromElement(document)
    }

    private val voeExtractor by lazy { VoeExtractor(client, headers) }
    private val vidaraExtractor by lazy { VidaraExtractor(client, headers) }
    private val firestreamExtractor by lazy { FirestreamExtractor(client, headers) }

    private fun videosFromElement(document: Document): List<Video> {
        val hosterSelection = preferences.getStringSet(PREF_SELECTION_KEY, PREF_SELECTION_DEFAULT)!!
        return document.select("ul.currentStreamLinks").parallelCatchingFlatMapBlocking { block ->
            // The links rotate through mirror domains, so only the label tells the hosters apart.
            val label = block.selectFirst("p.hostName")?.text().orEmpty().lowercase()
            val hoster = PREF_HOSTER_VALUES.firstOrNull { label.startsWith(it) }
                ?.takeIf { it in hosterSelection }
                ?: return@parallelCatchingFlatMapBlocking emptyList()
            val url = block.selectFirst("li > a")
                ?.let { link -> link.attr("abs:href").ifEmpty { link.attr("abs:data-player-url") } }
                .orEmpty()

            when (hoster) {
                "voe" -> voeExtractor.videosFromUrl(url)
                "vidara" -> vidaraExtractor.videosFromUrl(url)
                "firestream" -> firestreamExtractor.videosFromUrl(url)
                else -> emptyList()
            }
        }.ifEmpty { throw Exception("Kein unterstützter Hoster hat ein Video geliefert") }
    }

    override fun List<Video>.sort(): List<Video> {
        val hoster = preferences.getString(PREF_HOSTER_KEY, PREF_HOSTER_DEFAULT)!!
        return sortedByDescending { it.quality.startsWith(hoster, ignoreCase = true) }
    }

    override fun videoListSelector() = throw UnsupportedOperationException()

    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()

    override fun videoUrlParse(document: Document) = throw UnsupportedOperationException()

    // Search

    override fun searchAnimeFromElement(element: Element): SAnime {
        val anime = SAnime.create()
        anime.setUrlWithoutDomain(element.attr("href"))
        val file = element.select("img").attr("src")
        anime.thumbnail_url = "$baseUrl$file"
        anime.title = element.attr("title")
        return anime
    }

    override fun searchAnimeNextPageSelector(): String = "a.pageing:contains(vorwärts)"

    override fun searchAnimeSelector(): String = "article.liste > a"

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        // The site answers 404 to an encoded slash.
        val url = "$baseUrl/search/title".toHttpUrl().newBuilder()
            .addPathSegment(query.replace('/', ' ').trim())
            .addPathSegment(page.toString())
            .build()
        return GET(url, headers)
    }

    // Details

    override fun animeDetailsParse(document: Document): SAnime {
        val anime = SAnime.create()
        val file = document.select("img.cover2").attr("src")
        anime.thumbnail_url = "$baseUrl$file"
        anime.title = document.select("h2.bgDark").text()
        anime.genre = document.detailLinks("Genre")
        anime.description = document.select("#detail-content-list span[itemprop=description]").text()
        anime.author = document.detailLinks("Regie|Schöpfer")
        anime.artist = document.detailLinks("Schauspieler")
        anime.status = if (document.selectFirst(SERIES_EPISODE_SELECTOR) != null) SAnime.UNKNOWN else SAnime.COMPLETED
        return anime
    }

    private fun Document.detailLinks(label: String): String? = select("#detail-content-list > li:has(> p:matches($label)) > span > a")
        .joinToString { it.text() }
        .ifEmpty { null }

    // Latest

    override fun latestUpdatesNextPageSelector(): String = "a.pageing:contains(vorwärts)"

    override fun latestUpdatesFromElement(element: Element): SAnime {
        val anime = SAnime.create()
        anime.setUrlWithoutDomain(element.attr("href"))
        val file = element.select("img").attr("src")
        anime.thumbnail_url = "$baseUrl$file"
        anime.title = element.attr("title")
        return anime
    }

    override fun latestUpdatesRequest(page: Int): Request = GET("$baseUrl/page/$page")

    override fun latestUpdatesSelector(): String = "article.liste > a"

    // Preferences

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val hosterPref = ListPreference(screen.context).apply {
            key = PREF_HOSTER_KEY
            title = PREF_HOSTER_TITLE
            entries = PREF_HOSTER_ENTRIES
            entryValues = PREF_HOSTER_VALUES
            setDefaultValue(PREF_HOSTER_DEFAULT)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }
        val subSelection = MultiSelectListPreference(screen.context).apply {
            key = PREF_SELECTION_KEY
            title = PREF_SELECTION_TITLE
            entries = PREF_SELECTION_ENTRIES
            entryValues = PREF_SELECTION_VALUES
            setDefaultValue(PREF_SELECTION_DEFAULT)

            setOnPreferenceChangeListener { _, newValue ->
                preferences.edit().putStringSet(key, newValue as Set<String>).commit()
            }
        }
        screen.addPreference(hosterPref)
        screen.addPreference(subSelection)
    }

    companion object {
        private const val SERIES_EPISODE_SELECTOR = "ul.staffelEpisodenList a.getStaffelStream[href]"
        private val EPISODE_REGEX = Regex("""\bS(\d+)E(\d+)$""", RegexOption.IGNORE_CASE)

        // New keys: the old ones hold values of hosters the site no longer has.
        private const val PREF_HOSTER_KEY = "pref_hoster"
        private const val PREF_HOSTER_TITLE = "Standard-Hoster"
        private const val PREF_HOSTER_DEFAULT = "voe"
        private val PREF_HOSTER_ENTRIES = arrayOf(
            "Voe",
            "Vidara",
            "Firestream",
        )

        // Also the start of the label the site puts above each link.
        private val PREF_HOSTER_VALUES = arrayOf(
            "voe",
            "vidara",
            "firestream",
        )

        private const val PREF_SELECTION_KEY = "pref_hoster_selection"
        private const val PREF_SELECTION_TITLE = "Hoster auswählen"
        private val PREF_SELECTION_ENTRIES = PREF_HOSTER_ENTRIES
        private val PREF_SELECTION_VALUES = PREF_HOSTER_VALUES
        private val PREF_SELECTION_DEFAULT = PREF_SELECTION_VALUES.toSet()
    }
}
