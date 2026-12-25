package aniyomi.lib.vidhideextractor

import aniyomi.lib.playlistutils.PlaylistUtils
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import keiyoushi.lib.autoUnpacker
import keiyoushi.utils.UrlUtils
import keiyoushi.utils.bodyString
import keiyoushi.utils.parallelCatchingMapNotNull
import keiyoushi.utils.useAsJsoup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.TimeUnit

class VidHideExtractor(client: OkHttpClient, private val headers: Headers) {

    // A silent host must not hold up the video list for longer than this
    private val client = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val playlistUtils by lazy { PlaylistUtils(this.client, headers) }
    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
    }

    suspend fun videosFromUrl(url: String, videoNameGen: (String) -> String = { quality -> "VidHide - $quality" }): List<Video> {
        val response = client.newCall(GET(url, headers)).awaitSuccess()
        val playerUrl = response.request.url.toString()
        val script = extractScript(response) ?: return emptyList()
        val subtitleList = extractSubtitles(script, playerUrl)

        // The playlists are mirrors of one stream, so the first that plays is enough
        return withContext(Dispatchers.IO) {
            extractVideoUrl(script, playerUrl).firstNotNullOfOrNull { playlistUrl ->
                runCatching {
                    playlistUtils.extractFromHls(
                        playlistUrl,
                        referer = playerUrl,
                        videoNameGen = videoNameGen,
                        subtitleList = subtitleList,
                    )
                }.getOrDefault(emptyList())
                    .parallelCatchingMapNotNull { video -> video.takeIf { it.hasSegments() } }
                    .ifEmpty { null }
            }.orEmpty()
        }
    }

    /** The player often still serves its playlist when the host of the segments is gone. */
    private suspend fun Video.hasSegments(): Boolean {
        val videoHeaders = headers ?: this@VidHideExtractor.headers
        val segmentUrl = client.newCall(GET(url, videoHeaders)).awaitSuccess().bodyString()
            .lineSequence()
            .firstOrNull { it.isNotBlank() && !it.startsWith("#") }
            ?.let { UrlUtils.fixUrl(it.trim(), url) }
            ?: return false

        // A removed segment can be replaced by a picture that is shorter than one MPEG-TS packet
        val segmentHeaders = videoHeaders.newBuilder().set("Range", "bytes=0-${TS_PACKET_SIZE - 1}").build()
        return client.newCall(GET(segmentUrl, segmentHeaders)).await().use {
            it.isSuccessful && it.body.source().request(TS_PACKET_SIZE)
        }
    }

    private fun extractScript(response: Response): String? = response.useAsJsoup()
        .select("script")
        .find { it.html().contains("eval(function(p,a,c,k,e,d)") }
        ?.html()
        ?.let(::autoUnpacker)

    // The player takes `links.hls4||links.hls3||links.hls2`, but lists them in any order
    private fun extractVideoUrl(script: String, baseUrl: String): List<String> = sourceRegex
        .findAll(script)
        .sortedByDescending { it.groupValues[1] }
        .mapNotNull { UrlUtils.fixUrl(it.groupValues[2], baseUrl) }
        .distinct()
        .toList()

    private fun extractSubtitles(script: String, baseUrl: String): List<Track> = try {
        val subtitleStr = script
            .substringAfter("tracks")
            .substringAfter("[")
            .substringBefore("]")
        json.decodeFromString<List<TrackDto>>("[$subtitleStr]")
            .filter { it.kind.equals("captions", true) }
            .mapNotNull {
                UrlUtils.fixUrl(it.file, baseUrl)?.let { url ->
                    Track(url, it.label ?: "")
                }
            }
    } catch (_: SerializationException) {
        emptyList()
    }

    @Serializable
    private data class TrackDto(
        val file: String,
        val kind: String,
        val label: String? = null,
    )

    companion object {
        private const val TS_PACKET_SIZE = 188L

        // Capture both `https://domain/master.m3u8?query` and `/domain/master.m3u8?query`, with the key in front of it
        private val sourceRegex = Regex("""(?:"(hls\d)"\s*:\s*)?"((?:https?:/)?/[^"]*m3u8[^"]*)"""")
    }
}
