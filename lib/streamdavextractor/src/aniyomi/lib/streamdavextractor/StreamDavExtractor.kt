package aniyomi.lib.streamdavextractor

import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.OkHttpClient

// StreamDav has been gone since June 2025, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class StreamDavExtractor(client: OkHttpClient) {
    fun videosFromUrl(url: String, prefix: String = ""): List<Video> = emptyList()
}
