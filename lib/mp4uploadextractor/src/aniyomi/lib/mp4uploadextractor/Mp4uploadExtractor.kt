package aniyomi.lib.mp4uploadextractor

import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.lib.jsunpacker.JsUnpacker
import okhttp3.Headers
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class Mp4uploadExtractor(client: OkHttpClient) {

    private val client = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    /**
     * Names the video "[prefix]Mp4Upload - 720p[suffix]", without the host when [prefix] already has it
     * and without the resolution when the page doesn't tell it.
     */
    fun videosFromUrl(url: String, headers: Headers, prefix: String = "", suffix: String = ""): List<Video> {
        // The CDN refuses the referer of another site
        val newHeaders = headers.newBuilder()
            .set("referer", REFERER)
            .build()

        // The bare /<code> page only offers a download, the player is on the embed page
        val embedUrl = CODE_REGEX.find(url)?.let { "${REFERER}embed-${it.groupValues[1]}.html" } ?: url

        val doc = client.newCall(GET(embedUrl, newHeaders)).execute().asJsoup()

        val name = if (prefix.contains(HOST_NAME, true)) prefix.trimEnd(' ', '-') else "$prefix$HOST_NAME"

        doc.selectFirst("video[src], video source[src]")?.absUrl("src")?.takeIf(String::isNotEmpty)?.let { videoUrl ->
            val resolution = TITLE_REGEX.find(doc.title())?.let { " - ${it.value}" }.orEmpty()
            return listOf(Video(videoUrl, "$name$resolution$suffix", videoUrl, newHeaders))
        }

        // Older pages set the source in a script, a removed video has neither
        val script = doc.selectFirst("script:containsData(eval):containsData(p,a,c,k,e,d)")?.data()
            ?.let(JsUnpacker::unpackAndCombine)
            ?: doc.selectFirst("script:containsData(player.src)")?.data()
            ?: return emptyList()

        val videoUrl = script.substringAfter(".src(").substringBefore(")")
            .substringAfter("src:").substringAfter('"').substringBefore('"')

        val resolution = QUALITY_REGEX.find(script)?.groupValues?.let { "${it[1]}p" } ?: "Unknown resolution"

        return listOf(Video(videoUrl, "$name - $resolution$suffix", videoUrl, newHeaders))
    }

    companion object {
        private val CODE_REGEX by lazy { """//(?:www\.)?mp4upload\.com/(?:embed-)?([a-z0-9]{8,})""".toRegex() }
        private val QUALITY_REGEX by lazy { """\WHEIGHT=(\d+)""".toRegex() }
        private val TITLE_REGEX by lazy { """\d{3,4}p""".toRegex() }
        private const val HOST_NAME = "Mp4Upload"
        private const val REFERER = "https://www.mp4upload.com/"
    }
}
