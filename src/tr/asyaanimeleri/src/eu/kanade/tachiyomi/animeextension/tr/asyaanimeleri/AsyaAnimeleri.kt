package eu.kanade.tachiyomi.animeextension.tr.asyaanimeleri

import android.util.Base64
import aniyomi.lib.dailymotionextractor.DailymotionExtractor
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.fireplayerextractor.FireplayerExtractor
import aniyomi.lib.googledriveextractor.GoogleDriveExtractor
import aniyomi.lib.okruextractor.OkruExtractor
import aniyomi.lib.rpmextractor.RpmExtractor
import aniyomi.lib.rumbleextractor.RumbleExtractor
import aniyomi.lib.sibnetextractor.SibnetExtractor
import aniyomi.lib.vidmolyextractor.VidMolyExtractor
import aniyomi.lib.vkextractor.VkExtractor
import aniyomi.lib.voeextractor.VoeExtractor
import eu.kanade.tachiyomi.animeextension.tr.asyaanimeleri.AsyaAnimeleriFilters.CountryFilter
import eu.kanade.tachiyomi.animeextension.tr.asyaanimeleri.AsyaAnimeleriFilters.GenresFilter
import eu.kanade.tachiyomi.animeextension.tr.asyaanimeleri.AsyaAnimeleriFilters.NetworkFilter
import eu.kanade.tachiyomi.animeextension.tr.asyaanimeleri.AsyaAnimeleriFilters.OrderFilter
import eu.kanade.tachiyomi.animeextension.tr.asyaanimeleri.AsyaAnimeleriFilters.StatusFilter
import eu.kanade.tachiyomi.animeextension.tr.asyaanimeleri.AsyaAnimeleriFilters.StudioFilter
import eu.kanade.tachiyomi.animeextension.tr.asyaanimeleri.AsyaAnimeleriFilters.TypeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.multisrc.animestream.AnimeStream
import eu.kanade.tachiyomi.multisrc.animestream.AnimeStreamFilters
import eu.kanade.tachiyomi.network.GET
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.jsoup.nodes.Element
import java.text.SimpleDateFormat
import java.util.Locale

class AsyaAnimeleri :
    AnimeStream(
        "tr",
        "AsyaAnimeleri",
        "https://asyaanimeleri.top",
    ) {
    override val animeListUrl = "$baseUrl/series"

    override val dateFormatter by lazy {
        SimpleDateFormat("MMMM dd, yyyy", Locale("tr"))
    }

    override val client by lazy {
        network.client.newBuilder()
            .addInterceptor(ShittyProtectionInterceptor(network.client))
            .build()
    }

    // =============================== Search ===============================
    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val params = AsyaAnimeleriFilters.getSearchParameters(filters)
        return if (query.isNotEmpty()) {
            val url = "$baseUrl/page/$page/".toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .build()

            GET(url.toString(), headers)
        } else {
            val additional = params.run { listOf(genres, studios, countries, networks) }
                .filter(String::isNotBlank)
                .joinToString("&")

            val url = "$animeListUrl/?$additional".toHttpUrl().newBuilder()
                .addQueryParameter("page", "$page")
                .addIfNotBlank("status", params.status)
                .addIfNotBlank("type", params.type)
                .addIfNotBlank("order", params.order)
                .build()

            GET(url.toString(), headers)
        }
    }

    // ============================== Filters ===============================
    override val filtersSelector = "div.filter.dropdown > ul"

    override fun getFilterList(): AnimeFilterList = if (AnimeStreamFilters.filterInitialized()) {
        AnimeFilterList(
            GenresFilter("Tür"),
            StudioFilter("Stüdyo"),
            CountryFilter("Ülke"),
            NetworkFilter("Ağ"),
            AnimeFilter.Separator(),
            StatusFilter("Durum"),
            TypeFilter("Tip"),
            OrderFilter("Sirala"),
        )
    } else {
        AnimeFilterList(AnimeFilter.Header(filtersMissingWarning))
    }

    // =========================== Anime Details ============================
    override val animeStatusText = "Durum"
    override val animeArtistText = "Stüdyo"

    override fun parseStatus(statusString: String?): Int = when (statusString?.trim()?.lowercase()) {
        "tamamlandı" -> SAnime.COMPLETED
        "devam ediyor" -> SAnime.ONGOING
        else -> SAnime.UNKNOWN
    }

    // ============================== Episodes ==============================
    override val episodePrefix = "Bölüm"

    // Some episodes bundle several, such as "1-5"
    override fun getEpisodeNumber(epNum: String) = EPISODE_NUMBER_REGEX.find(epNum)?.value?.toFloatOrNull() ?: 0F

    // ============================ Video Links =============================
    override val prefQualityValues = listOf("1080p", "720p", "480p", "360p", "240p", "144p")

    private val vkExtractor by lazy { VkExtractor(client, headers) }
    private val okruExtractor by lazy { OkruExtractor(client) }
    private val sibnetExtractor by lazy { SibnetExtractor(client) }
    private val googleDriveExtractor by lazy { GoogleDriveExtractor(client, headers) }
    private val doodExtractor by lazy { DoodExtractor(client) }
    private val rpmExtractor by lazy { RpmExtractor(client, headers) }
    private val rumbleExtractor by lazy { RumbleExtractor(client, headers) }
    private val fireplayerExtractor by lazy { FireplayerExtractor(client) }
    private val dailymotionExtractor by lazy { DailymotionExtractor(client, headers) }
    private val vidMolyExtractor by lazy { VidMolyExtractor(client, headers) }
    private val voeExtractor by lazy { VoeExtractor(client, headers) }

    // Some servers hold the bare embed url instead of an iframe
    override suspend fun getHosterUrl(encodedData: String): String {
        val embed = if (encodedData.startsWith("http")) encodedData else String(Base64.decode(encodedData, Base64.DEFAULT))
        return embed.trim().toHttpUrlOrNull()?.toString() ?: super.getHosterUrl(encodedData)
    }

    // The server names are free text ("GDRİVE", "VİP", "Stream"...), so match the embed's host instead
    override suspend fun getVideoList(url: String, name: String): List<Video> {
        val httpUrl = url.toHttpUrlOrNull() ?: return emptyList()
        val host = httpUrl.host
        return when {
            FIREPLAYER_PATH_REGEX.matches(httpUrl.encodedPath) -> fireplayerExtractor.videosFromUrl(url, { "VIP - $it" })

            host.isAny("vk.com", "vk.ru", "vkvideo.ru") -> vkExtractor.videosFromUrl(url)

            host.isAny("ok.ru") -> okruExtractor.videosFromUrl(url)

            host.isAny("sibnet.ru") -> sibnetExtractor.videosFromUrl(url)

            host.isAny("drive.google.com") -> {
                val id = DRIVE_ID_REGEX.find(httpUrl.encodedPath)?.groupValues?.get(1)
                    ?: httpUrl.queryParameter("id")
                    ?: return emptyList()
                googleDriveExtractor.videosFromUrl(id, "Google Drive")
            }

            host.isAny("voe.sx") -> voeExtractor.videosFromUrl(url)

            host.startsWith("vidmoly.") -> vidMolyExtractor.videosFromUrl(url)

            host.isAny("dailymotion.com") -> dailymotionExtractor.videosFromUrl(url)

            host.isAny("rumble.com") -> rumbleExtractor.videosFromUrl(url, prefix = "Rumble:")

            "dood" in host || host.isAny("dsvplay.com", "playmogo.com") -> doodExtractor.videosFromUrl(url)

            name.trim().equals("vp", true) -> rpmExtractor.videosFromUrl(url, siteHost = baseUrl.toHttpUrl().host, prefix = "VP:")

            else -> emptyList()
        }
    }

    private fun String.isAny(vararg domains: String) = domains.any { this == it || endsWith(".$it") }

    // ============================= Utilities ==============================
    private fun HttpUrl.Builder.addIfNotBlank(query: String, value: String) = apply {
        if (value.isNotBlank()) {
            addQueryParameter(query, value)
        }
    }

    // Overriding to prevent removing the ?resize part.
    // Without it, some images simply don't load (????)
    // Turkish source moment. That's why i prefer greeks.
    override fun Element.getImageUrl(): String? = when {
        hasAttr("data-src") -> attr("abs:data-src")
        hasAttr("data-lazy-src") -> attr("abs:data-lazy-src")
        hasAttr("srcset") -> attr("abs:srcset").substringBefore(" ")
        else -> attr("abs:src")
    }

    companion object {
        private val EPISODE_NUMBER_REGEX = Regex("""^\d+(?:\.\d+)?""")
        private val DRIVE_ID_REGEX = Regex("""/d/([\w-]+)""")
        private val FIREPLAYER_PATH_REGEX = Regex("""/video/[a-f0-9]{32}/?""")
    }
}
