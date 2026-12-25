package aniyomi.lib.vidoextractor

import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.OkHttpClient

// vido.lol has been gone since 2026, and its successor vidon.to has none of the old videos, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class VidoExtractor(client: OkHttpClient) {
    fun videosFromUrl(url: String, prefix: String = ""): List<Video> = emptyList()
}
