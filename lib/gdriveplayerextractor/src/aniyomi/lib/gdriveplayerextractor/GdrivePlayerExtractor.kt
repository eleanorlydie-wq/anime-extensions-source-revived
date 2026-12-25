package aniyomi.lib.gdriveplayerextractor

import android.util.Base64
import aniyomi.lib.googledriveextractor.GoogleDriveExtractor
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.GET
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.experimental.xor

class GdrivePlayerExtractor(client: OkHttpClient) {

    // A silent host must not hold up the video list for longer than this
    private val client = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    /**
     * Returns the original Google Drive file and the player's HLS stream, which is small and only there
     * for files that the player has converted.
     *
     * The player's own MP4 links, which it uses for files that are not converted yet, are left out: they answer 404.
     */
    fun videosFromUrl(url: String, name: String, headers: Headers): List<Video> {
        val playerUrl = url.toHttpUrl().withMainDomain()
        val body = client.newCall(GET(playerUrl, headers)).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            response.body.string()
        }
        val config = decodeConfig(body) ?: return emptyList()

        val title = "$PLAYER_NAME - $name"
        val subtitles = config["SUB"]?.let(playerUrl::resolve)
            ?.let { listOf(Track(it.toString(), "Subtitles")) }
            .orEmpty()

        val driveVideos = config["SWARM"]?.let { driveId ->
            // The HLS stream is still playable when Google Drive fails
            runCatching { GoogleDriveExtractor(client, headers).videosFromUrl(driveId, title) }.getOrNull()
        }.orEmpty().map { Video(it.url, it.quality, it.videoUrl, it.headers, subtitles) }

        val hlsVideo = config["HLS"]?.let(playerUrl::resolve)?.toString()
            ?.let { Video(it, "$title (HLS)", it, subtitleTracks = subtitles) }

        return driveVideos + listOfNotNull(hlsVideo)
    }

    // Only the host may change, the query can hold links to the other domains
    private fun HttpUrl.withMainDomain(): HttpUrl = newBuilder()
        .host(host.replace(REGEX_OTHER_DOMAIN, "gdriveplayer.to"))
        .build()

    /** The page's script is base64 text, XORed with the key next to it. Variables that are not set are left out. */
    private fun decodeConfig(body: String): Map<String, String>? {
        val (key, data) = REGEX_CONFIG.find(body)?.destructured ?: return null
        val keyBytes = key.toByteArray()
        val bytes = Base64.decode(data.unescapeSlashes(), Base64.DEFAULT)
        val script = ByteArray(bytes.size) { bytes[it] xor keyBytes[it % keyBytes.size] }.decodeToString()
        return REGEX_VARIABLE.findAll(script).associate { it.groupValues[1] to it.groupValues[2].unescapeSlashes() }
    }

    private fun String.unescapeSlashes() = replace("\\/", "/")

    companion object {
        private const val PLAYER_NAME = "GDRIVE"

        private val REGEX_OTHER_DOMAIN by lazy { """gdriveplayer\.(?:us|me)$""".toRegex() }
        private val REGEX_CONFIG by lazy { """="([^"]+)",\w+=atob\("([^"]+)"\)""".toRegex() }
        private val REGEX_VARIABLE by lazy { """\b(HLS|SUB|SWARM)="([^"]+)"""".toRegex() }
    }
}
