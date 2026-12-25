package aniyomi.lib.googledriveextractor

import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class GoogleDriveExtractor(client: OkHttpClient, private val headers: Headers) {

    companion object {
        private const val ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
    }

    private val client = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val cookieList = client.cookieJar.loadForRequest("https://drive.google.com".toHttpUrl())

    fun videosFromUrl(itemId: String, videoName: String = "Video"): List<Video> {
        val url = "https://drive.usercontent.google.com/download?id=$itemId"
        val docHeaders = headers.newBuilder().apply {
            set("Accept", ACCEPT)
            set("Cookie", cookieList.toStr())
            // With the referer of another site, the confirmation page comes back instead of the file
            removeAll("Referer")
        }.build()

        val docResp = client.newCall(
            GET(url, docHeaders),
        ).execute()

        if (!docResp.isSuccessful) {
            docResp.close()
            return emptyList()
        }

        // Small files are sent without confirmation
        if (docResp.body.contentType()?.subtype != "html") {
            docResp.close()
            return listOf(
                Video(url, videoName, url, docHeaders),
            )
        }

        val document = docResp.asJsoup()

        // Pages without this form are errors, such as a login or an exceeded quota
        val form = document.selectFirst("form#download-form") ?: return emptyList()

        val itemSize = document.selectFirst("span.uc-name-size")
            ?.let { " ${it.ownText().trim()} " }
            ?: ""

        val videoUrl = url.toHttpUrl().newBuilder().apply {
            form.select("input[type=hidden]").forEach {
                setQueryParameter(it.attr("name"), it.attr("value"))
            }
        }.build().toString()

        return listOf(
            Video(videoUrl, videoName + itemSize, videoUrl, docHeaders),
        )
    }

    private fun List<Cookie>.toStr(): String = this.joinToString("; ") { "${it.name}=${it.value}" }
}
