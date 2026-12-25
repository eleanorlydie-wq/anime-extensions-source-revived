package aniyomi.lib.streamlareextractor

import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.OkHttpClient

// Streamlare and all its mirror domains have been gone since 2023, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class StreamlareExtractor(client: OkHttpClient) {
    fun videosFromUrl(url: String, prefix: String = "", suffix: String = ""): List<Video> = emptyList()
}
