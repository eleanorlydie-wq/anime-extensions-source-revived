package aniyomi.lib.cdaextractor

import aniyomi.lib.playlistutils.PlaylistUtils
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.utils.parallelCatchingFlatMapBlocking
import keiyoushi.utils.toJsonBody
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.OkHttpClient
import uy.kohesive.injekt.injectLazy
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class CdaExtractor(client: OkHttpClient) {

    private val client = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val json: Json by injectLazy()

    fun getVideosFromUrl(url: String, headers: Headers, prefix: String): List<Video> {
        val embedHeaders = headers.newBuilder()
            .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            .build()

        val document = client.newCall(
            GET(url, headers = embedHeaders),
        ).execute().asJsoup()

        // Nic lepszego nie wymyśliłem jak ktoś kto przegląda ten kod znajdzie sposób lepszy to chetnie przyjme radę <3
        // Do you have any idea how to write it differently? I will accept advice!

        val deletedMessage = "Materiał na który wskazywał ten link został usunięty przez jego właściciela lub Administratora!"

        if (document.toString().contains(deletedMessage)) return emptyList()

        val playerData = document.selectFirst("div[player_data]") ?: return emptyList()

        val data = json.decodeFromString<PlayerData>(playerData.attr("player_data"))

        val file = data.video.file.orEmpty()
        val hlsUrl = data.video.manifest_apple.orEmpty()

        // Newer uploads carry no progressive file, only HLS and DASH manifests.
        if (file.isBlank() && hlsUrl.isNotBlank()) {
            return PlaylistUtils(client, headers).extractFromHls(
                hlsUrl,
                videoNameGen = { "${prefix}cda.pl - $it" },
            )
        }

        return data.video.qualities.entries.parallelCatchingFlatMapBlocking { quality ->
            val isFileQuality = file.isNotBlank() && quality.value == data.video.quality
            val videoUrl = if (isFileQuality && file.startsWith("http")) {
                file
            } else if (isFileQuality && quality.value != "lq") {
                decryptFile(file)
            } else {
                val jsonBody = """
                    {
                        "jsonrpc": "2.0",
                        "method": "videoGetLink",
                        "id": 1,
                        "params": [
                            "${data.video.id}",
                            "${quality.value}",
                            ${data.video.ts},
                            "${data.video.hash2}",
                            {}
                        ]
                    }
                """.trimIndent().toJsonBody()
                val postHeaders = Headers.headersOf(
                    "Content-Type",
                    "application/json",
                    "X-Requested-With",
                    "XMLHttpRequest",
                )
                val response = client.newCall(
                    POST("https://www.cda.pl/", headers = postHeaders, body = jsonBody),
                ).execute()
                val parsed = json.decodeFromString<PostResponse>(
                    response.body.string(),
                )
                parsed.result.resp
            }
            listOf(Video(videoUrl, "${prefix}cda.pl - ${quality.key}", videoUrl))
        }
    }

    // Credit: https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/extractor/cda.py
    private fun decryptFile(a: String): String {
        var decrypted = a
        listOf("_XDDD", "_CDA", "_ADC", "_CXD", "_QWE", "_Q5", "_IKSDE").forEach { p ->
            decrypted = decrypted.replace(p, "")
        }
        decrypted = URLDecoder.decode(decrypted, StandardCharsets.UTF_8.toString())
        val b = mutableListOf<Char>()
        decrypted.forEach { c ->
            val f = c.code
            b.add(if (f in 33..126) (33 + (f + 14) % 94).toChar() else c)
        }
        decrypted = b.joinToString("")
        decrypted = decrypted.replace(".cda.mp4", "")
        listOf(".2cda.pl", ".3cda.pl").forEach { p ->
            decrypted = decrypted.replace(p, ".cda.pl")
        }
        if ("/upstream" in decrypted) {
            decrypted = decrypted.replace("/upstream", ".mp4/upstream")
            return "https://$decrypted"
        }
        return "https://$decrypted.mp4"
    }

    @Serializable
    data class PlayerData(
        val video: VideoObject,
    ) {
        @Serializable
        data class VideoObject(
            val id: String,
            val file: String? = null,
            val manifest_apple: String? = null,
            val quality: String,
            val qualities: Map<String, String>,
            val ts: Int,
            val hash2: String,
        )
    }

    @Serializable
    data class PostResponse(
        val result: ResultObject,
    ) {
        @Serializable
        data class ResultObject(
            val resp: String,
        )
    }
}
