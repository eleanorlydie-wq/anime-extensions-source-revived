package aniyomi.lib.vidbomextractor

import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.Headers
import okhttp3.OkHttpClient

// VidBom, VidShare and all their mirror domains have been gone since December 2025, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class VidBomExtractor(client: OkHttpClient) {
    fun videosFromUrl(url: String, headers: Headers? = null): List<Video> = emptyList()
}
