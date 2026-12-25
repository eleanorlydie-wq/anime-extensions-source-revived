package aniyomi.lib.doodextractor

import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.GET
import okhttp3.Headers
import okhttp3.OkHttpClient
import java.net.URI
import java.util.concurrent.TimeUnit

class DoodExtractor(client: OkHttpClient) {

    private val client = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    fun videoFromUrl(
        url: String,
        prefix: String? = null,
        redirect: Boolean = true,
        externalSubs: List<Track> = emptyList(),
    ): Video? {
        return runCatching {
            val response = client.newCall(GET(url)).execute()
            // pass_md5 only answers on the host that served the page, whatever URL was asked for.
            val pageUrl = response.request.url.toString()

            val doodHost = getBaseUrl(pageUrl)
            val content = response.body.string()
            if (!content.contains("'/pass_md5/")) return null

            // Obtener la calidad del título de la página
            val extractedQuality = Regex("\\d{3,4}p")
                .find(content.substringAfter("<title>").substringBefore("</title>"))
                ?.groupValues
                ?.getOrNull(0)

            // Determinar la calidad a usar
            val newQuality = listOfNotNull(
                prefix,
                "Doodstream " + (extractedQuality ?: (if (redirect) "mirror" else "")),
            ).joinToString(" - ")

            // Obtener el hash MD5
            val md5 = doodHost + (Regex("/pass_md5/[^']*").find(content)?.value ?: return null)
            val token = md5.substringAfterLast("/")
            val randomString = createHashTable()
            val expiry = System.currentTimeMillis()

            // Obtener la URL del video
            val videoUrlStart = client.newCall(
                GET(
                    md5,
                    Headers.headersOf("referer", pageUrl),
                ),
            ).execute().body.string()
            if (!videoUrlStart.startsWith("http")) return null
            val videoUrl = "$videoUrlStart$randomString?token=$token&expiry=$expiry"
            Video(videoUrl, newQuality, videoUrl, headers = doodHeaders(doodHost), subtitleTracks = externalSubs)
        }.getOrNull()
    }

    fun videosFromUrl(
        url: String,
        quality: String? = null,
        redirect: Boolean = true,
    ): List<Video> {
        val video = videoFromUrl(url, quality, redirect)
        return video?.let(::listOf) ?: emptyList()
    }

    // Método para generar una cadena aleatoria
    private fun createHashTable(length: Int = 10): String {
        val alphabet = ('A'..'Z') + ('a'..'z') + ('0'..'9')
        return buildString {
            repeat(length) {
                append(alphabet.random())
            }
        }
    }

    // Método para obtener la base de la URL
    private fun getBaseUrl(url: String): String = URI(url).let {
        "${it.scheme}://${it.host}"
    }

    // Método para obtener headers personalizados
    private fun doodHeaders(baseUrl: String) = Headers.Builder().apply {
        add("User-Agent", "Aniyomi")
        add("Referer", "$baseUrl/")
    }.build()
}
