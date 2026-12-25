package aniyomi.lib.lycorisextractor

import android.util.Base64
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import keiyoushi.utils.bodyString
import keiyoushi.utils.parallelCatchingFlatMap
import keiyoushi.utils.parseAs
import keiyoushi.utils.useAsJsoup
import kotlinx.serialization.Serializable
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class LycorisExtractor(client: OkHttpClient) {

    // A silent host must not hold up the video list for longer than this.
    private val client = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    companion object {
        private const val GETLNKURL = "https://www.lycoris.cafe/api/watch/getVideoLink"

        /** Ends a reply that has to be decoded. */
        private const val ENCODED_SUFFIX = "LC"
        private const val ENCODED_SHIFT = 7

        /** Stands between the addresses of the same file on two hosts. */
        private const val MIRROR_SEPARATOR = " or "
    }

    // Credit: https://github.com/skoruppa/docchi-stremio-addon/blob/main/app/players/lycoris.py
    suspend fun getVideosFromUrl(url: String, headers: Headers, prefix: String): List<Video> {
        val document = client.newCall(
            GET(url, headers = headers),
        ).awaitSuccess().useAsJsoup()

        val script =
            document.selectFirst("script[type='application/json']")?.data() ?: return emptyList()

        val scriptData = script.parseAs<ScriptBody>()

        val data = scriptData.body.parseAs<ScriptEpisode>()

        val linkList = fetchVideoLinks(data.episodeInfo.id.toString())

        return listOf("1080p" to linkList.FHD, "720p" to linkList.HD, "480p" to linkList.SD)
            .filterNot { (_, links) -> links.isNullOrBlank() }
            .ifEmpty { listOf("1080p" to linkList.Source) }
            .parallelCatchingFlatMap { (quality, links) ->
                val link = links.orEmpty().split(MIRROR_SEPARATOR).map { it.trim() }.firstOrNull { checkLink(it) }
                    ?: return@parallelCatchingFlatMap emptyList()
                listOf(Video(link, "${prefix}lycoris.cafe - $quality", link))
            }
    }

    private suspend fun fetchVideoLinks(episodeId: String): VideoLinksApi {
        val url: HttpUrl = GETLNKURL.toHttpUrl().newBuilder()
            .addQueryParameter("id", episodeId)
            .build()

        return decodeLinks(client.newCall(GET(url)).awaitSuccess().bodyString()).parseAs<VideoLinksApi>()
    }

    /** The site's player reads its reply the same way: from the end, each character 7 lower, as base64. */
    private fun decodeLinks(reply: String): String {
        val encoded = reply.trim()
        if (!encoded.endsWith(ENCODED_SUFFIX)) return encoded

        val base64 = encoded.removeSuffix(ENCODED_SUFFIX).reversed()
            .map { it - ENCODED_SHIFT }.joinToString("")
        return String(Base64.decode(base64, Base64.DEFAULT))
    }

    private suspend fun checkLink(link: String): Boolean {
        if (!link.startsWith("https://")) return false

        return runCatching {
            client.newCall(GET(link)).await().use { it.code == 200 }
        }.getOrDefault(false)
    }

    @Serializable
    data class ScriptBody(
        val body: String,
    )

    @Serializable
    data class ScriptEpisode(
        val episodeInfo: EpisodeInfo,
    )

    @Serializable
    data class EpisodeInfo(
        val id: Int? = null,
    )

    @Serializable
    data class VideoLinksApi(
        val HD: String? = null,
        val SD: String? = null,
        val FHD: String? = null,
        val Source: String? = null,
    )
}
