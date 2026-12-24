package eu.kanade.tachiyomi.animeextension.de.filmpalast.extractors

import aniyomi.lib.playlistutils.PlaylistUtils
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonRequestBody
import kotlinx.serialization.Serializable
import okhttp3.CacheControl
import okhttp3.Headers
import okhttp3.OkHttpClient

class FirestreamExtractor(private val client: OkHttpClient, private val headers: Headers) {

    private val playlistUtils by lazy { PlaylistUtils(client, headers) }

    fun videosFromUrl(url: String): List<Video> {
        // The token in the page can be used only once, so the page must not come from the cache.
        val response = client.newCall(GET(url, headers, CacheControl.FORCE_NETWORK)).execute()
        // firestream.to redirects to the domain that serves the player and its API.
        val embedUrl = response.request.url
        val document = response.asJsoup()

        val id = embedUrl.pathSegments.lastOrNull { it.isNotEmpty() } ?: return emptyList()
        val blob = document.selectFirst("script#token-blob")?.data()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return emptyList()
        val origin = "${embedUrl.scheme}://${embedUrl.host}"
        val videoHeaders = headers.newBuilder()
            .set("Referer", embedUrl.toString())
            .set("Origin", origin)
            .build()

        val playback = client.newCall(
            POST("$origin/api/videos/$id/resolve", videoHeaders, ResolveRequest(blob).toJsonRequestBody()),
        ).execute().parseAs<ResolveResponse>()

        val subtitles = document.selectFirst("script#video-data")?.data()
            ?.let { data -> runCatching { data.parseAs<VideoData>() }.getOrNull() }
            ?.video?.subtitles.orEmpty()
            .mapNotNull { subtitle -> embedUrl.resolve(subtitle.url)?.let { Track(it.toString(), subtitle.label) } }

        if (playback.playbackFormat == "hls") {
            return listOfNotNull(playback.signedVideoUrl, playback.signedVideoSdUrl)
                .mapNotNull { embedUrl.resolve(it)?.toString() }
                .flatMap { playlistUrl ->
                    playlistUtils.extractFromHls(
                        playlistUrl,
                        referer = embedUrl.toString(),
                        masterHeaders = videoHeaders,
                        videoHeaders = videoHeaders,
                        videoNameGen = { "Firestream - $it" },
                        subtitleList = subtitles,
                    )
                }
        }

        return listOfNotNull(
            (playback.signedVideoMp4Url ?: playback.signedVideoUrl)?.let { it to "HD" },
            (playback.signedVideoSdMp4Url ?: playback.signedVideoSdUrl)?.let { it to "SD" },
        ).mapNotNull { (path, quality) ->
            val videoUrl = embedUrl.resolve(path)?.toString() ?: return@mapNotNull null
            Video(videoUrl, "Firestream - $quality", videoUrl, headers = videoHeaders, subtitleTracks = subtitles)
        }
    }

    @Serializable
    private class ResolveRequest(private val blob: String)

    @Serializable
    private class ResolveResponse(
        val playbackFormat: String? = null,
        val signedVideoUrl: String? = null,
        val signedVideoSdUrl: String? = null,
        val signedVideoMp4Url: String? = null,
        val signedVideoSdMp4Url: String? = null,
    )

    @Serializable
    private class VideoData(val video: VideoInfo? = null)

    @Serializable
    private class VideoInfo(val subtitles: List<SubtitleDto>? = null)

    @Serializable
    private class SubtitleDto(val url: String, val label: String = "Untertitel")
}
